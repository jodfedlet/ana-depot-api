package com.anadepot.core.payment.serviceImpl;

import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEventType;
import com.anadepot.core.payment.model.ManualPaymentQuery;
import com.anadepot.core.payment.model.StaffAlertType;
import com.anadepot.core.payment.repository.ManualPaymentRepository;
import com.anadepot.core.payment.repository.ReceiptStorage;
import com.anadepot.core.payment.service.ManualPaymentAdminService;
import com.anadepot.core.payment.service.ManualPaymentRecorder;
import com.anadepot.core.payment.service.ManualPaymentService.ReceiptLink;
import com.anadepot.core.payment.service.PaymentService;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.reservation.model.ReservationStatus;
import com.anadepot.core.reservation.repository.ReservationRepository;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.Fingerprint;
import com.anadepot.core.shared.IdempotencyService;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.PageResult;
import com.anadepot.core.shared.TransactionBoundary;
import com.anadepot.core.shared.money.Money;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

/**
 * Staff verification. Every decision: needs an idempotency key, locks the reservation and then the payment (same order as the customer's receipt submission), changes the state through
 * {@link ManualPayment}'s guarded transitions, and records history + customer message + team alert + audit in the same transaction through {@link ManualPaymentRecorder}. Confirming also
 * posts the money to the ledger ({@link PaymentService#recordVerifiedManualPayment}); a customer never reaches any of this (the HTTP layer requires PAYMENTS_VERIFY).
 */
public class ManualPaymentAdminServiceImpl implements ManualPaymentAdminService {

	private final ManualPaymentRepository repository;
	private final ReservationRepository reservations;
	private final PaymentService ledger;
	private final ReceiptStorage storage;
	private final IdempotencyService idempotency;
	private final TransactionBoundary tx;
	private final Clock clock;
	private final ManualPaymentRecorder support;
	private final Duration downloadUrlTtl;

	public ManualPaymentAdminServiceImpl(ManualPaymentRepository repository, ReservationRepository reservations, PaymentService ledger, ReceiptStorage storage, IdempotencyService idempotency,
			TransactionBoundary tx, Clock clock, ManualPaymentRecorder support, Duration downloadUrlTtl) {
		this.repository = repository;
		this.reservations = reservations;
		this.ledger = ledger;
		this.storage = storage;
		this.idempotency = idempotency;
		this.tx = tx;
		this.clock = clock;
		this.support = support;
		this.downloadUrlTtl = downloadUrlTtl;
	}

	@Override
	public PageResult<Entry> queue(ManualPaymentQuery query, PageRequest page) {
		var result = repository.page(query, page);
		var items = result.items().stream().map(p -> {
			var r = reservations.findById(p.reservationId()).orElse(null);
			return new Entry(p, r == null ? null : r.reference(), r == null ? null : (r.contact().firstName() + " " + r.contact().lastName()).strip());
		}).toList();
		return new PageResult<>(items, result.page(), result.size(), result.totalItems());
	}

	@Override
	public Detail detail(UUID id) {
		var payment = repository.find(id).orElseThrow(() -> new NotFoundException("Manual payment", id));
		var reservation = reservations.findById(payment.reservationId()).orElseThrow(() -> new NotFoundException("Reservation", payment.reservationId()));
		var receipts = repository.receipts(id);
		var current = receipts.stream().filter(r -> r.id().equals(payment.currentReceiptId())).findFirst();
		int elsewhere = current.map(r -> repository.otherPaymentsWithSameFile(id, r.sha256())).orElse(0);
		return new Detail(payment, reservation, receipts, repository.events(id), elsewhere);
	}

	@Override
	public ReceiptLink openReceipt(UUID id, UUID receiptId, Actor actor) {
		var payment = repository.find(id).orElseThrow(() -> new NotFoundException("Manual payment", id));
		var wanted = receiptId != null ? receiptId : payment.currentReceiptId();
		if (wanted == null) {
			throw NotFoundException.withCode("receipt_not_found", "This payment has no receipt yet.");
		}
		var receipt = repository.findReceipt(wanted).filter(r -> r.manualPaymentId().equals(id)).orElseThrow(() -> NotFoundException.withCode("receipt_not_found", "Receipt not found."));
		var link = ManualPaymentServiceImpl.link(storage, receipt, downloadUrlTtl);
		tx.inTransaction(() -> {
			var reservation = reservations.findById(payment.reservationId()).orElseThrow();
			// opening a customer's receipt is itself a recorded act: who looked at which evidence, and when
			support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.RECEIPT_VIEWED, payment.status(), payment, reservation, actor, null, receipt.id(), null, null, null, null));
		});
		return link;   // handed out only after the view has been recorded
	}

	@Override
	public ManualPayment startReview(UUID id, Actor actor, String key) {
		return decide(id, actor, key, "review", "", (payment, reservation) -> {
			var before = payment.status();
			payment.startReview(actor.userId(), clock.instant());
			repository.update(payment);
			support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.REVIEW_STARTED, before, payment, reservation, actor, null, payment.currentReceiptId(), null,
					NotificationType.MANUAL_PAYMENT_UNDER_REVIEW, null, null));
		});
	}

	@Override
	public ManualPayment confirm(UUID id, Money verified, Actor actor, String key) {
		if (verified == null) {
			throw new DomainRuleViolation("amount_invalid", "The verified amount is required");
		}
		return decide(id, actor, key, "confirm", verified.toString(), (payment, reservation) -> {
			var before = payment.status();
			if (!before.awaitingDecision()) {
				throw new DomainRuleViolation("invalid_status", "A payment cannot be confirmed while it is " + before);
			}
			if (payment.currentReceiptId() == null) {
				throw new DomainRuleViolation("receipt_required", "A payment cannot be confirmed without a receipt");
			}
			if (!verified.equals(payment.expected())) {
				throw new DomainRuleViolation("amount_mismatch", "The verified amount must equal the amount due (" + payment.expected() + ")");
			}
			// money truth: the ledger entry and the confirmation commit together, or neither does. The customer's "payment received" message is queued by the ledger posting itself.
			var posted = ledger.recordVerifiedManualPayment(reservation.id(), verified, payment.method(), "manual:" + payment.id(), actor);
			payment.confirm(actor.userId(), clock.instant(), verified, posted.id());
			boolean ended = !reservation.status().isOpen() && reservation.status() != ReservationStatus.COLLECTED;
			if (ended) {
				payment.flagAttention("paid_reservation_closed", clock.instant());
			}
			repository.update(payment);
			support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.CONFIRMED, before, payment, reservation, actor, null, payment.currentReceiptId(), verified, null,
					ended ? StaffAlertType.PAYMENT_NEEDS_ATTENTION : null, payment.id().toString()));
		});
	}

	@Override
	public ManualPayment reject(UUID id, String reason, boolean allowResubmission, Actor actor, String key) {
		return decide(id, actor, key, "reject", reason + "|" + allowResubmission, (payment, reservation) -> {
			var before = payment.status();
			payment.reject(actor.userId(), clock.instant(), reason, allowResubmission);
			repository.update(payment);
			support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.REJECTED, before, payment, reservation, actor, payment.reason(), payment.currentReceiptId(), null,
					NotificationType.MANUAL_PAYMENT_REJECTED, null, null));
		});
	}

	@Override
	public ManualPayment requestResubmission(UUID id, String reason, Actor actor, String key) {
		return decide(id, actor, key, "resubmit", String.valueOf(reason), (payment, reservation) -> {
			var before = payment.status();
			payment.requestResubmission(actor.userId(), clock.instant(), reason);
			repository.update(payment);
			support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.RESUBMISSION_REQUESTED, before, payment, reservation, actor, payment.reason(), payment.currentReceiptId(), null,
					NotificationType.MANUAL_PAYMENT_RESUBMISSION_REQUESTED, null, null));
		});
	}

	@Override
	public long awaitingDecision() {
		return repository.countAwaitingDecision();
	}

	private interface Decision {
		void apply(ManualPayment payment, Reservation reservation);
	}

	private ManualPayment decide(UUID id, Actor actor, String key, String op, String params, Decision decision) {
		if (key == null || key.isBlank()) {
			throw new DomainRuleViolation("idempotency_key_required", "An idempotency key is required to decide on a payment");
		}
		if (actor == null || actor.userId() == null) {
			throw new DomainRuleViolation("actor_required", "A payment decision is made by an identified staff member");
		}
		var fingerprint = Fingerprint.of(id, op, params);
		return idempotency.run(key, "staff:" + actor.userId(), "manual_payment." + op, fingerprint, () -> tx.inTransaction(() -> {
			var found = repository.find(id).orElseThrow(() -> new NotFoundException("Manual payment", id));
			var reservation = reservations.findByIdForUpdate(found.reservationId()).orElseThrow(() -> new NotFoundException("Reservation", found.reservationId()));
			var payment = repository.findForUpdate(id).orElseThrow(() -> new NotFoundException("Manual payment", id));
			decision.apply(payment, reservation);
			return id;
		}), done -> repository.find(done).orElseThrow(() -> new NotFoundException("Manual payment", done)));
	}
}
