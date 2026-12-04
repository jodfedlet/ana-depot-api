package com.anadepot.core.payment.serviceImpl;

import com.anadepot.core.catalog.model.UploadStatus;
import com.anadepot.core.catalog.repository.StagingStorage;
import com.anadepot.core.customer.repository.CustomerRepository;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentEventType;
import com.anadepot.core.payment.model.ManualPaymentReceipt;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.model.ReceiptFile;
import com.anadepot.core.payment.model.ReceiptUploadIntent;
import com.anadepot.core.payment.model.StaffAlertType;
import com.anadepot.core.payment.repository.ManualPaymentRepository;
import com.anadepot.core.payment.repository.PaymentMethodSettingsRepository;
import com.anadepot.core.payment.repository.ReceiptStorage;
import com.anadepot.core.payment.repository.ReceiptUploadRepository;
import com.anadepot.core.payment.service.ManualPaymentRecorder;
import com.anadepot.core.payment.service.ManualPaymentService;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.payment.service.PaymentMethodSettingsService;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.reservation.repository.ReservationRepository;
import com.anadepot.core.reservation.service.ReservationPaymentHook;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.ActorKind;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.core.shared.Fingerprint;
import com.anadepot.core.shared.IdempotencyService;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.core.shared.TransactionBoundary;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The customer side of MonCash / NatCash and the hooks the reservation use cases call. Lock order is ALWAYS reservation, then manual payment (staff decisions use the same order), so a
 * receipt and a decision racing for one payment are serialised and cannot deadlock. A receipt arrives through a direct upload into temporary private storage; what is accepted is a
 * copy of the bytes the backend itself checked, written to the receipts bucket under a new key. If the submission is not recorded, that copy is deleted again.
 */
public class ManualPaymentServiceImpl implements ManualPaymentService, ReservationPaymentHook {

	private static final String STAGING_PREFIX = "receipt-uploads/";

	private static final Set<com.anadepot.core.reservation.model.ReservationStatus> OPEN = Set.of(com.anadepot.core.reservation.model.ReservationStatus.PENDING_REVIEW,
			com.anadepot.core.reservation.model.ReservationStatus.CONFIRMED, com.anadepot.core.reservation.model.ReservationStatus.PREPARING,
			com.anadepot.core.reservation.model.ReservationStatus.READY_FOR_PICKUP);

	private final ManualPaymentRepository repository;
	private final PaymentMethodSettingsRepository settings;
	private final PaymentMethodSettingsService methods;
	private final ReservationRepository reservations;
	private final CustomerRepository customers;
	private final ReceiptStorage storage;
	private final StagingStorage staging;
	private final ReceiptUploadRepository uploads;
	private final IdempotencyService idempotency;
	private final TransactionBoundary tx;
	private final Clock clock;
	private final ManualPaymentRecorder support;
	private final long maxReceiptBytes;
	private final Duration uploadUrlTtl;
	private final Duration downloadUrlTtl;
	private final Duration abandonedAfter;

	public ManualPaymentServiceImpl(ManualPaymentRepository repository, PaymentMethodSettingsRepository settings, PaymentMethodSettingsService methods, ReservationRepository reservations,
			CustomerRepository customers, ReceiptStorage storage, StagingStorage staging, ReceiptUploadRepository uploads, IdempotencyService idempotency, TransactionBoundary tx, Clock clock,
			ManualPaymentRecorder support, long maxReceiptBytes, Duration uploadUrlTtl, Duration downloadUrlTtl, Duration abandonedAfter) {
		this.repository = repository;
		this.settings = settings;
		this.methods = methods;
		this.reservations = reservations;
		this.customers = customers;
		this.storage = storage;
		this.staging = staging;
		this.uploads = uploads;
		this.idempotency = idempotency;
		this.tx = tx;
		this.clock = clock;
		this.support = support;
		this.maxReceiptBytes = maxReceiptBytes;
		this.uploadUrlTtl = uploadUrlTtl;
		this.downloadUrlTtl = downloadUrlTtl;
		this.abandonedAfter = abandonedAfter;
	}

	// ---- reservation hooks (run inside the reservation's transaction) --------------------------------------------------

	@Override
	public void validateChoice(PaymentMethod method) {
		if (method != null && (!method.isManual() || !methods.availableMethods().contains(method))) {
			throw new DomainRuleViolation("payment_method_unavailable", "This payment method is not available");
		}
	}

	@Override
	public void onSubmitted(Reservation r, PaymentMethod method, Actor actor) {
		support.alert(StaffAlertType.RESERVATION_NEW, r.id().toString(), r, null);
		if (method == null) {
			return;
		}
		validateChoice(method);   // again, now that the number is read: an administrator may have disabled the method meanwhile
		var setting = settings.find(method).filter(s -> s.available()).orElseThrow(() -> new DomainRuleViolation("payment_method_unavailable", "This payment method is not available"));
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
	public UploadTicket requestReceiptUpload(ReservationAccess access, String contentType, long sizeBytes, String key) {
		if (key == null || key.isBlank()) {
			throw new DomainRuleViolation("idempotency_key_required", "An idempotency key is required to submit a receipt");
		}
		var reservation = authorize(access);
		var type = ReceiptFile.declaredType(contentType, sizeBytes, maxReceiptBytes);
		requireStorage();
		var fingerprint = Fingerprint.of(reservation.id(), type, sizeBytes);
		var created = new boolean[1];
		var intent = idempotency.run(key, "reservation:" + reservation.id(), "manual_payment.receipt_upload", fingerprint, () -> tx.inTransaction(() -> {
			var open = lockSubmittable(reservation.id());
			var now = clock.instant();
			var id = UUID.randomUUID();
			created[0] = true;
			return uploads.save(new ReceiptUploadIntent(id, open.payment().id(), reservation.id(), STAGING_PREFIX + reservation.id() + "/" + id + "." + ReceiptFile.extensionOf(type), type, sizeBytes,
					UploadStatus.REQUESTED, now.plus(uploadUrlTtl), null, now, null)).id();
		}), id -> uploads.findById(id).orElseThrow());
		if (intent.status() == UploadStatus.VERIFIED) {
			return new UploadTicket(intent.id(), intent.declaredContentType(), intent.declaredSize(), null);
		}
		requireRequested(intent);
		var ttl = uploadUrlTtl;
		if (!created[0]) {   // a repeated request never gets a URL that outlives the original one
			ttl = Duration.between(clock.instant(), intent.expiresAt());
			if (ttl.compareTo(Duration.ofSeconds(1)) < 0) {
				throw new DomainRuleViolation("upload_expired", "The upload window has expired; request a new upload");
			}
		}
		return new UploadTicket(intent.id(), intent.declaredContentType(), intent.declaredSize(), staging.presignPut(intent.stagingKey(), intent.declaredContentType(), intent.declaredSize(), ttl));
	}

	@Override
	public CustomerView completeReceiptUpload(ReservationAccess access, UUID uploadId) {
		var reservation = authorize(access);
		// an upload of another reservation looks exactly like a missing one
		var intent = uploads.findById(uploadId).filter(u -> u.reservationId().equals(reservation.id())).orElseThrow(() -> new NotFoundException("Upload", uploadId));
		if (intent.status() == UploadStatus.VERIFIED) {
			return viewOf(reservation.id());
		}
		requireRequested(intent);
		if (clock.instant().isAfter(intent.expiresAt().plus(abandonedAfter))) {
			throw new DomainRuleViolation("upload_expired", "The upload window has expired; request a new upload");
		}
		requireStorage();
		var file = read(intent);   // network calls: outside any transaction
		if (file == null) {
			// nothing there: either nothing was sent yet (it can still be), or a concurrent completion has just finished with it
			if (uploads.findById(uploadId).orElseThrow().status() == UploadStatus.VERIFIED) {
				return viewOf(reservation.id());
			}
			throw new DomainRuleViolation("upload_missing", "No file has been uploaded");
		}
		var receiptId = UUID.randomUUID();
		var objectKey = "payment-receipts/" + reservation.id() + "/" + intent.manualPaymentId() + "/" + receiptId + "." + file.extension();
		storage.put(objectKey, file.bytes(), file.contentType());
		boolean attached;
		try {
			attached = tx.inTransaction(() -> {
				try {
					var done = attach(reservation.id(), uploadId, receiptId, objectKey, file, access);
					if (!done) {
						deleteQuietly(objectKey);   // a concurrent completion won
					}
					return done;
				} catch (RuntimeException e) {
					deleteQuietly(objectKey);   // rolls back: nothing refers to this copy
					throw e;
				}
			});
		} catch (DomainRuleViolation refused) {
			reject(intent);   // a duplicate, a closed reservation or a payment that no longer takes receipts: this upload is spent
			throw refused;
		}
		if (attached) {
			deleteTemporaryQuietly(intent);
		}
		return viewOf(reservation.id());
	}

	/** The temporary object checked against what was authorized; null if there is nothing there. A file that is not what was declared spends the upload. */
	private ReceiptFile read(ReceiptUploadIntent intent) {
		var stored = staging.inspect(intent.stagingKey(), 1).orElse(null);
		if (stored == null) {
			return null;
		}
		try {
			ReceiptFile.declaredType(intent.declaredContentType(), stored.size(), intent.declaredSize());
			if (stored.contentType() == null || !stored.contentType().equalsIgnoreCase(intent.declaredContentType())) {
				throw new FieldValidationException(List.of(new FieldIssue("file", "content_mismatch")));
			}
			var bytes = staging.read(intent.stagingKey()).orElse(null);
			return bytes == null ? null : ReceiptFile.of(bytes, intent.declaredContentType(), intent.declaredSize());
		} catch (FieldValidationException invalid) {
			reject(intent);
			throw invalid;
		}
	}

	private boolean attach(UUID reservationId, UUID uploadId, UUID receiptId, String objectKey, ReceiptFile file, ReservationAccess access) {
		var reservation = reservations.findByIdForUpdate(reservationId).orElseThrow(() -> new NotFoundException("Reservation", reservationId));
		var payment = lockPayment(reservationId);
		var intent = uploads.findByIdForUpdate(uploadId).orElseThrow(() -> new NotFoundException("Upload", uploadId));
		if (intent.status() == UploadStatus.VERIFIED) {
			return false;
		}
		requireRequested(intent);
		requireSubmittable(reservation, payment);
		if (!payment.id().equals(intent.manualPaymentId())) {
			throw new DomainRuleViolation("upload_not_pending", "This upload belongs to an earlier payment request");
		}
		if (repository.receiptHashExists(payment.id(), file.sha256())) {
			throw new DomainRuleViolation("receipt_duplicate", "This file was already submitted for this payment. Send a different receipt.");
		}
		var now = clock.instant();
		var actor = actorOf(access);
		var resubmission = payment.isResubmission();
		var before = payment.status();
		repository.insertReceipt(new ManualPaymentReceipt(receiptId, payment.id(), payment.receiptCount() + 1, objectKey, file.contentType(), file.bytes().length, file.sha256(), now, actor));
		payment.submitReceipt(receiptId, now);
		repository.update(payment);
		uploads.save(intent.completed(receiptId, now));
		support.record(new ManualPaymentRecorder.Change(ManualPaymentEventType.RECEIPT_SUBMITTED, before, payment, reservation, actor, null, receiptId, payment.expected(),
				NotificationType.MANUAL_PAYMENT_RECEIPT_SUBMITTED, resubmission ? StaffAlertType.RECEIPT_RESUBMITTED : StaffAlertType.RECEIPT_SUBMITTED, receiptId.toString()));
		return true;
	}

	@Override
	public ReceiptLink receipt(ReservationAccess access, UUID receiptId) {
		var reservation = authorize(access);
		var payment = repository.findByReservation(reservation.id()).orElseThrow(() -> NotFoundException.withCode("receipt_not_found", "Receipt not found."));
		var receipt = repository.findReceipt(receiptId).filter(r -> r.manualPaymentId().equals(payment.id()))
				.orElseThrow(() -> NotFoundException.withCode("receipt_not_found", "Receipt not found."));
		return link(storage, receipt, downloadUrlTtl);
	}

	@Override
	public int expireAbandonedUploads() {
		if (!staging.configured()) {
			return 0;
		}
		var cutoff = clock.instant().minus(abandonedAfter);
		int count = 0;
		for (var stale : uploads.findStaleRequested(cutoff)) {
			if (close(stale.id(), UploadStatus.EXPIRED)) {
				count++;
			}
		}
		// Also removes whatever was PUT again with a still-valid URL after an upload had been completed or rejected.
		for (var finished : uploads.findUndeletedTemporaries(cutoff)) {
			staging.delete(finished.stagingKey());
			tx.inTransaction(() -> uploads.markTemporaryDeleted(finished.id(), clock.instant()));
		}
		return count;
	}

	private void reject(ReceiptUploadIntent intent) {
		if (close(intent.id(), UploadStatus.REJECTED)) {
			deleteTemporaryQuietly(intent);
		}
	}

	private boolean close(UUID uploadId, UploadStatus status) {
		return tx.inTransaction(() -> {
			var current = uploads.findByIdForUpdate(uploadId).orElseThrow();
			if (current.status() != UploadStatus.REQUESTED) {
				return false;
			}
			uploads.save(current.closed(status, clock.instant()));
			return true;
		});
	}

	/** The caller has already passed the ownership or staff check for this receipt. */
	static ReceiptLink link(ReceiptStorage storage, ManualPaymentReceipt receipt, Duration ttl) {
		var download = storage.presignDownload(receipt.storageKey(), receipt.contentType(), "receipt." + ReceiptFile.extensionOf(receipt.contentType()), ttl)
				.orElseThrow(() -> NotFoundException.withCode("receipt_not_found", "Receipt not found."));
		return new ReceiptLink(download.url(), receipt.contentType(), download.expiresAt());
	}

	// ---- helpers -------------------------------------------------------------------------------------------------

	private void requireStorage() {
		if (!storage.configured() || !staging.configured()) {
			throw new DomainRuleViolation("storage_not_configured", "Receipts cannot be stored right now");
		}
	}

	private static void requireRequested(ReceiptUploadIntent intent) {
		if (intent.status() != UploadStatus.REQUESTED) {
			throw new DomainRuleViolation("upload_not_pending", "This upload can no longer be completed (" + intent.status() + ")");
		}
	}

	private record Open(Reservation reservation, ManualPayment payment) {
	}

	private Open lockSubmittable(UUID reservationId) {
		var reservation = reservations.findByIdForUpdate(reservationId).orElseThrow(() -> new NotFoundException("Reservation", reservationId));
		var payment = lockPayment(reservationId);
		requireSubmittable(reservation, payment);
		return new Open(reservation, payment);
	}

	private ManualPayment lockPayment(UUID reservationId) {
		var found = repository.findByReservation(reservationId).orElseThrow(() -> NotFoundException.withCode("manual_payment_not_found", "This reservation has no MonCash or NatCash payment."));
		return repository.findForUpdate(found.id()).orElseThrow();
	}

	private void requireSubmittable(Reservation reservation, ManualPayment payment) {
		if (!OPEN.contains(reservation.status())) {
			throw new DomainRuleViolation("reservation_closed", "This reservation is no longer open, so a receipt cannot be submitted");
		}
		if (!payment.canSubmitReceipt()) {
			payment.submitReceipt(UUID.randomUUID(), clock.instant());   // throws the precise reason (wrong status, or the receipt limit)
		}
	}

	private CustomerView viewOf(UUID reservationId) {
		return customerView(reservations.findById(reservationId).orElseThrow(() -> new NotFoundException("Reservation", reservationId)), repository.findByReservation(reservationId).orElseThrow());
	}

	private void deleteTemporaryQuietly(ReceiptUploadIntent intent) {
		try {
			staging.delete(intent.stagingKey());
		} catch (RuntimeException ignored) {
			// the object is private and unreferenced; the scheduled cleanup removes it
		}
	}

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
