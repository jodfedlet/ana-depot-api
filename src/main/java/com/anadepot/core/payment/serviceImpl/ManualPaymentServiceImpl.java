package com.anadepot.core.payment.serviceImpl;

import com.anadepot.core.customer.repository.CustomerRepository;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentEventType;
import com.anadepot.core.payment.model.ManualPaymentReceipt;
import com.anadepot.core.payment.model.ManualPaymentStatus;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.model.ReceiptFile;
import com.anadepot.core.payment.model.StaffAlertType;
import com.anadepot.core.payment.repository.ManualPaymentRepository;
import com.anadepot.core.payment.repository.PaymentMethodSettingsRepository;
import com.anadepot.core.payment.repository.ReceiptStorage;
import com.anadepot.core.payment.service.ManualPaymentRecorder;
import com.anadepot.core.payment.service.ManualPaymentService;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.payment.service.PaymentMethodSettingsService;
import com.anadepot.core.reservation.model.FulfillmentMethod;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.reservation.repository.ReservationRepository;
import com.anadepot.core.reservation.service.ReservationPaymentHook;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.ActorKind;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.Fingerprint;
import com.anadepot.core.shared.IdempotencyService;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.core.shared.TransactionBoundary;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.time.Clock;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The customer side of MonCash / NatCash and the hooks the reservation use cases call. Lock order is ALWAYS reservation, then manual payment (staff decisions use the same order), so a
 * receipt and a decision racing for one payment are serialised and cannot deadlock. The receipt file is written to private storage first; if anything after it fails the object is
 * deleted again, so a failed submission leaves no state and no stray file.
 */
public class ManualPaymentServiceImpl implements ManualPaymentService, ReservationPaymentHook, com.anadepot.core.payment.service.ManualInstructions {

	private static final Set<com.anadepot.core.reservation.model.ReservationStatus> OPEN = Set.of(com.anadepot.core.reservation.model.ReservationStatus.PENDING_REVIEW,
			com.anadepot.core.reservation.model.ReservationStatus.CONFIRMED, com.anadepot.core.reservation.model.ReservationStatus.PREPARING,
			com.anadepot.core.reservation.model.ReservationStatus.READY_FOR_PICKUP);

	private final ManualPaymentRepository repository;
	private final PaymentMethodSettingsRepository settings;
	private final PaymentMethodSettingsService methods;
	private final ReservationRepository reservations;
	private final CustomerRepository customers;
	private final ReceiptStorage storage;
	private final IdempotencyService idempotency;
	private final TransactionBoundary tx;
	private final Clock clock;
	private final ManualPaymentRecorder support;
	private final long maxReceiptBytes;
	private final com.anadepot.core.payment.service.CheckoutPaymentRules rules;

	public ManualPaymentServiceImpl(ManualPaymentRepository repository, PaymentMethodSettingsRepository settings, PaymentMethodSettingsService methods, ReservationRepository reservations,
			CustomerRepository customers, ReceiptStorage storage, IdempotencyService idempotency, TransactionBoundary tx, Clock clock, ManualPaymentRecorder support, long maxReceiptBytes,
			com.anadepot.core.payment.service.CheckoutPaymentRules rules) {
		this.rules = rules;
		this.repository = repository;
		this.settings = settings;
		this.methods = methods;
		this.reservations = reservations;
		this.customers = customers;
		this.storage = storage;
		this.idempotency = idempotency;
		this.tx = tx;
		this.clock = clock;
		this.support = support;
		this.maxReceiptBytes = maxReceiptBytes;
	}

	// ---- reservation hooks (run inside the reservation's transaction) --------------------------------------------------

	@Override
	public PaymentMethod resolveChoice(PaymentMethod requested, FulfillmentMethod fulfillment, SupportedCurrency currency) {
		var method = requested != null ? requested : fulfillment == FulfillmentMethod.PICKUP ? PaymentMethod.CASH_AT_PICKUP : null;
		if (method == null) {
			throw new DomainRuleViolation("payment_method_required", "Choose how to pay for a delivery order");
		}
		if (!rules.offered(method, fulfillment, currency)) {
			throw new DomainRuleViolation("payment_method_unavailable", "This payment method is not available");
		}
		return method;
	}

	@Override
	public void onSubmitted(Reservation r, PaymentMethod method, Actor actor) {
		support.alert(StaffAlertType.RESERVATION_NEW, r.id().toString(), r, null);
		if (method != null && method.isManual()) {
			issue(r, method, actor);
		}
	}

	// ---- the customer changes how they pay (inside the caller's transaction) ------------------------------------------

	@Override
	public void requireReplaceable(UUID reservationId) {
		repository.findByReservation(reservationId).ifPresent(p -> {
			if (p.status() == ManualPaymentStatus.RECEIPT_SUBMITTED || p.status() == ManualPaymentStatus.UNDER_REVIEW || p.status() == ManualPaymentStatus.CONFIRMED) {
				throw new DomainRuleViolation("payment_in_progress", "The store is checking the receipt of this order");
			}
		});
	}

	@Override
	public void replace(Reservation r, PaymentMethod next, Actor actor) {
		var found = repository.findByReservation(r.id()).filter(p -> p.status() != ManualPaymentStatus.CANCELLED);
		if (found.isPresent()) {
			var payment = repository.findForUpdate(found.get().id()).orElseThrow();
			var before = payment.status();
			if (payment.onReservationClosed(clock.instant()) == ManualPayment.ClosureOutcome.CANCELLED) {   // nothing was claimed: the old request is closed
				repository.update(payment);
				support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.CANCELLED, before, payment, r, actor, null, null, null, null, null, null));
			}
		}
		if (next.isManual()) {
			issue(r, next, actor);
		}
	}

	/** MonCash / NatCash instructions: the number and the amount are frozen now. */
	private void issue(Reservation r, PaymentMethod method, Actor actor) {
		// the setting is read again, now that the number is needed: an administrator may have disabled the method meanwhile
		var setting = settings.find(method).filter(s -> s.available() && methods.availableMethods().contains(method))
				.orElseThrow(() -> new DomainRuleViolation("payment_method_unavailable", "This payment method is not available"));
		var total = r.totals().amounts().stream().findFirst().orElseThrow(() -> new DomainRuleViolation("amount_invalid", "There is nothing to pay on this reservation"));
		var payment = repository.insert(ManualPayment.issue(r.id(), method, total, setting.phone(), clock.instant()));
		support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.INSTRUCTIONS_ISSUED, null, payment, r, actor, null, null, total, NotificationType.MANUAL_PAYMENT_INSTRUCTIONS,
				StaffAlertType.PAYMENT_REQUIRED, payment.id().toString()));
	}

	@Override
	public void onClosed(Reservation r, Actor actor) {
		if (actor != null && actor.kind() == ActorKind.CUSTOMER && r.status() == com.anadepot.core.reservation.model.ReservationStatus.CANCELLED) {
			support.alert(StaffAlertType.RESERVATION_CANCELLED_BY_CUSTOMER, r.id().toString(), r, null);
		}
		var found = repository.findByReservation(r.id());
		if (found.isEmpty()) {
			return;
		}
		var payment = repository.findForUpdate(found.get().id()).orElseThrow();
		var before = payment.status();
		switch (payment.onReservationClosed(clock.instant())) {
			case CANCELLED -> {
				repository.update(payment);
				support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.CANCELLED, before, payment, r, actor, null, null, null, null, null, null));
			}
			case NEEDS_ATTENTION -> {
				repository.update(payment);
				support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.ATTENTION_FLAGGED, before, payment, r, actor, payment.attentionReason(), null, null, null,
						StaffAlertType.PAYMENT_NEEDS_ATTENTION, payment.id().toString()));
			}
			case UNCHANGED -> {
			}
		}
	}

	// ---- customer ------------------------------------------------------------------------------------------------

	@Override
	public Optional<CustomerView> view(ReservationAccess access) {
		var reservation = authorize(access);
		return repository.findByReservation(reservation.id()).map(p -> customerView(reservation, p));
	}

	@Override
	public CustomerView submitReceipt(ReservationAccess access, ReceiptUpload upload, String key) {
		if (key == null || key.isBlank()) {
			throw new DomainRuleViolation("idempotency_key_required", "An idempotency key is required to submit a receipt");
		}
		var reservation = authorize(access);
		var file = ReceiptFile.of(upload == null ? null : upload.bytes(), upload == null ? null : upload.contentType(), maxReceiptBytes);
		if (!storage.configured()) {
			throw new DomainRuleViolation("storage_not_configured", "Receipts cannot be stored right now");
		}
		var fingerprint = Fingerprint.of(reservation.id(), file.sha256());
		return idempotency.run(key, "reservation:" + reservation.id(), "manual_payment.receipt", fingerprint, () -> tx.inTransaction(() -> doSubmit(reservation.id(), file, access)),
				id -> customerView(reservations.findById(id).orElseThrow(() -> new NotFoundException("Reservation", id)), repository.findByReservation(id).orElseThrow()));
	}

	private UUID doSubmit(UUID reservationId, ReceiptFile file, ReservationAccess access) {
		var reservation = reservations.findByIdForUpdate(reservationId).orElseThrow(() -> new NotFoundException("Reservation", reservationId));
		var found = repository.findByReservation(reservationId).orElseThrow(() -> NotFoundException.withCode("manual_payment_not_found", "This reservation has no MonCash or NatCash payment."));
		var payment = repository.findForUpdate(found.id()).orElseThrow();
		if (!OPEN.contains(reservation.status())) {
			throw new DomainRuleViolation("reservation_closed", "This reservation is no longer open, so a receipt cannot be submitted");
		}
		if (!payment.canSubmitReceipt()) {
			payment.submitReceipt(UUID.randomUUID(), clock.instant());   // throws the precise reason (wrong status, or the receipt limit)
		}
		if (repository.receiptHashExists(payment.id(), file.sha256())) {
			throw new DomainRuleViolation("receipt_duplicate", "This file was already submitted for this payment. Send a different receipt.");
		}
		var now = clock.instant();
		var receiptId = UUID.randomUUID();
		var objectKey = "payment-receipts/" + reservationId + "/" + payment.id() + "/" + receiptId + "." + file.extension();
		var actor = actorOf(access);
		storage.put(objectKey, file.bytes(), file.contentType());
		try {
			var resubmission = payment.isResubmission();
			var before = payment.status();
			repository.insertReceipt(new ManualPaymentReceipt(receiptId, payment.id(), payment.receiptCount() + 1, objectKey, file.contentType(), file.bytes().length, file.sha256(), now, actor));
			payment.submitReceipt(receiptId, now);
			repository.update(payment);
			support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.RECEIPT_SUBMITTED, before, payment, reservation, actor, null, receiptId, payment.expected(),
					NotificationType.MANUAL_PAYMENT_RECEIPT_SUBMITTED, resubmission ? StaffAlertType.RECEIPT_RESUBMITTED : StaffAlertType.RECEIPT_SUBMITTED, receiptId.toString()));
		} catch (RuntimeException e) {
			deleteQuietly(objectKey);
			throw e;
		}
		return reservationId;
	}

	@Override
	public ReceiptContent receipt(ReservationAccess access, UUID receiptId) {
		var reservation = authorize(access);
		var payment = repository.findByReservation(reservation.id()).orElseThrow(() -> NotFoundException.withCode("receipt_not_found", "Receipt not found."));
		var receipt = repository.findReceipt(receiptId).filter(r -> r.manualPaymentId().equals(payment.id()))
				.orElseThrow(() -> NotFoundException.withCode("receipt_not_found", "Receipt not found."));
		var bytes = storage.read(receipt.storageKey()).orElseThrow(() -> NotFoundException.withCode("receipt_not_found", "Receipt not found."));
		return new ReceiptContent(bytes, receipt.contentType());
	}

	// ---- helpers -------------------------------------------------------------------------------------------------

	private CustomerView customerView(Reservation reservation, ManualPayment payment) {
		var events = repository.events(payment.id()).stream().filter(ManualPaymentServiceImpl::customerVisible).toList();
		return new CustomerView(reservation, payment, repository.receipts(payment.id()), events);
	}

	/** Staff reads of the receipt and internal flags are not part of what the customer is shown. */
	private static boolean customerVisible(ManualPaymentEvent e) {
		return e.type() != ManualPaymentEventType.RECEIPT_VIEWED && e.type() != ManualPaymentEventType.ATTENTION_FLAGGED;
	}

	/** The reservation, only for someone who proves ownership. Unknown reference, wrong phone and somebody else's reservation are the same answer. */
	private Reservation authorize(ReservationAccess access) {
		var reference = access.reference() == null ? "" : access.reference().strip().toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
		return reservations.findByReference(reference).filter(r -> owns(r, access))
				.orElseThrow(() -> NotFoundException.withCode("reservation_not_found", "No reservation matches this reference and phone number."));
	}

	private boolean owns(Reservation r, ReservationAccess access) {
		if (access.userId() != null && r.customerId() != null) {
			var mine = customers.findByAuthUserId(access.userId());
			if (mine.isPresent() && mine.get().id().equals(r.customerId())) {
				return true;
			}
		}
		return access.phone() != null && r.phoneMatches(access.phone());
	}

	private static Actor actorOf(ReservationAccess access) {
		return access.userId() == null ? Actor.guest() : new Actor(ActorKind.CUSTOMER, access.userId());
	}

	private void deleteQuietly(String objectKey) {
		try {
			storage.delete(objectKey);
		} catch (RuntimeException ignored) {
			// the object is private and unreferenced: a failed cleanup is not worth hiding the original failure
		}
	}
}
