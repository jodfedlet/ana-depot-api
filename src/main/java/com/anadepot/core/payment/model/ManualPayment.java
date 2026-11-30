package com.anadepot.core.payment.model;

import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.money.Money;
import java.time.Instant;
import java.util.UUID;

/**
 * A MonCash / NatCash payment of ONE reservation (one currency per reservation, so one payment). The customer pays outside the platform; this object only tracks the claim and its
 * verification. All transitions are guarded here, so no caller can reach CONFIRMED without a receipt and a verifying staff member, or confirm twice.
 *
 * <p>{@code recipientPhone} is the number AS SHOWN to the customer when the instructions were issued: a later change of the store's configuration never alters it.
 * {@code expected} is the reservation's total in its own currency, fixed at creation (the customer can never change it).
 */
public final class ManualPayment {

	/** A customer may submit at most this many receipts for one payment (storage abuse and endless ping-pong are bounded). */
	public static final int MAX_RECEIPTS = 5;
	public static final int MAX_REASON = 1000;

	private final UUID id;
	private final UUID reservationId;
	private final PaymentMethod method;
	private final Money expected;
	private final String recipientPhone;
	private final Instant createdAt;
	private ManualPaymentStatus status;
	private boolean resubmissionAllowed;
	private int receiptCount;
	private UUID currentReceiptId;
	private String reason;
	private UUID reviewStartedBy;
	private Instant reviewStartedAt;
	private UUID decidedBy;
	private Instant decidedAt;
	private Money verified;
	private UUID ledgerPaymentId;
	private boolean requiresAttention;
	private String attentionReason;
	private long version;
	private Instant updatedAt;

	public ManualPayment(UUID id, UUID reservationId, PaymentMethod method, Money expected, String recipientPhone, ManualPaymentStatus status, boolean resubmissionAllowed, int receiptCount,
			UUID currentReceiptId, String reason, UUID reviewStartedBy, Instant reviewStartedAt, UUID decidedBy, Instant decidedAt, Money verified, UUID ledgerPaymentId, boolean requiresAttention,
			String attentionReason, long version, Instant createdAt, Instant updatedAt) {
		this.id = id;
		this.reservationId = reservationId;
		this.method = method;
		this.expected = expected;
		this.recipientPhone = recipientPhone;
		this.status = status;
		this.resubmissionAllowed = resubmissionAllowed;
		this.receiptCount = receiptCount;
		this.currentReceiptId = currentReceiptId;
		this.reason = reason;
		this.reviewStartedBy = reviewStartedBy;
		this.reviewStartedAt = reviewStartedAt;
		this.decidedBy = decidedBy;
		this.decidedAt = decidedAt;
		this.verified = verified;
		this.ledgerPaymentId = ledgerPaymentId;
		this.requiresAttention = requiresAttention;
		this.attentionReason = attentionReason;
		this.version = version;
		this.createdAt = createdAt;
		this.updatedAt = updatedAt;
	}

	/** Instructions issued for a new reservation: the number and the amount are frozen now. */
	public static ManualPayment issue(UUID reservationId, PaymentMethod method, Money expected, String recipientPhone, Instant now) {
		if (!method.isManual()) {
			throw new DomainRuleViolation("payment_method_unavailable", "Only MonCash and NatCash are paid this way");
		}
		if (!expected.isPositive()) {
			throw new DomainRuleViolation("amount_invalid", "There is nothing to pay on this reservation");
		}
		return new ManualPayment(UUID.randomUUID(), reservationId, method, expected, recipientPhone, ManualPaymentStatus.AWAITING_PAYMENT, true, 0, null, null, null, null, null, null, null, null,
				false, null, 0, now, now);
	}

	// ---- customer ------------------------------------------------------------------------------------------------

	/** The customer may send a receipt now (first one, a requested correction, or a replacement after a rejection that allowed it). */
	public boolean canSubmitReceipt() {
		var open = status == ManualPaymentStatus.AWAITING_PAYMENT || status == ManualPaymentStatus.RESUBMISSION_REQUIRED || (status == ManualPaymentStatus.REJECTED && resubmissionAllowed);
		return open && receiptCount < MAX_RECEIPTS;
	}

	/** True when the receipt replaces one that staff refused or asked to correct (the team is told differently). */
	public boolean isResubmission() {
		return status == ManualPaymentStatus.REJECTED || status == ManualPaymentStatus.RESUBMISSION_REQUIRED;
	}

	public void submitReceipt(UUID receiptId, Instant now) {
		if (!canSubmitReceipt()) {
			var code = receiptCount >= MAX_RECEIPTS && status != ManualPaymentStatus.CONFIRMED ? "receipt_limit_reached" : "invalid_status";
			throw new DomainRuleViolation(code, code.equals("invalid_status") ? "A receipt cannot be submitted while the payment is " + status : "The maximum number of receipts was reached; contact the store");
		}
		this.currentReceiptId = receiptId;
		this.receiptCount++;
		this.status = ManualPaymentStatus.RECEIPT_SUBMITTED;
		this.reason = null;
		this.reviewStartedBy = null;
		this.reviewStartedAt = null;
		touch(now);
	}

	// ---- staff verification --------------------------------------------------------------------------------------

	public void startReview(UUID reviewer, Instant now) {
		if (status != ManualPaymentStatus.RECEIPT_SUBMITTED) {
			throw new DomainRuleViolation("invalid_status", "Only a payment with a new receipt can be taken for review (current: " + status + ")");
		}
		this.status = ManualPaymentStatus.UNDER_REVIEW;
		this.reviewStartedBy = reviewer;
		this.reviewStartedAt = now;
		touch(now);
	}

	/** Verified amount and currency must be exactly what was expected: a different amount is rejected or corrected, never confirmed. */
	public void confirm(UUID reviewer, Instant now, Money verifiedAmount, UUID paymentId) {
		requireDecidable("confirmed");
		if (currentReceiptId == null) {
			throw new DomainRuleViolation("receipt_required", "A payment cannot be confirmed without a receipt");
		}
		if (!verifiedAmount.equals(expected)) {
			throw new DomainRuleViolation("amount_mismatch", "The verified amount must equal the amount due (" + expected + "); reject the receipt or ask for a corrected one");
		}
		this.status = ManualPaymentStatus.CONFIRMED;
		this.verified = verifiedAmount;
		this.ledgerPaymentId = paymentId;
		this.reason = null;
		this.decidedBy = reviewer;
		this.decidedAt = now;
		touch(now);
	}

	public void reject(UUID reviewer, Instant now, String why, boolean allowResubmission) {
		requireDecidable("rejected");
		var clean = requireReason(why);   // validate BEFORE changing anything: a refused decision leaves the payment exactly as it was
		this.status = ManualPaymentStatus.REJECTED;
		this.reason = clean;
		this.resubmissionAllowed = allowResubmission;
		this.requiresAttention = false;
		this.decidedBy = reviewer;
		this.decidedAt = now;
		touch(now);
	}

	public void requestResubmission(UUID reviewer, Instant now, String why) {
		requireDecidable("sent back for a corrected receipt");
		var clean = requireReason(why);
		this.status = ManualPaymentStatus.RESUBMISSION_REQUIRED;
		this.reason = clean;
		this.resubmissionAllowed = true;
		this.requiresAttention = false;
		this.decidedBy = reviewer;
		this.decidedAt = now;
		touch(now);
	}

	// ---- reservation ended ---------------------------------------------------------------------------------------

	public enum ClosureOutcome {
		/** Nothing was claimed yet: the request is closed. */
		CANCELLED,
		/** Money may have been sent (receipt waiting) or was confirmed: staff must act, the request stays as it is. */
		NEEDS_ATTENTION,
		/** Already closed or already flagged. */
		UNCHANGED
	}

	/** The reservation was rejected, cancelled or expired. */
	public ClosureOutcome onReservationClosed(Instant now) {
		switch (status) {
			case AWAITING_PAYMENT, RESUBMISSION_REQUIRED, REJECTED -> {
				this.status = ManualPaymentStatus.CANCELLED;
				touch(now);
				return ClosureOutcome.CANCELLED;
			}
			case RECEIPT_SUBMITTED, UNDER_REVIEW, CONFIRMED -> {
				if (requiresAttention) {
					return ClosureOutcome.UNCHANGED;
				}
				this.requiresAttention = true;
				this.attentionReason = status == ManualPaymentStatus.CONFIRMED ? "paid_reservation_closed" : "receipt_pending_reservation_closed";
				touch(now);
				return ClosureOutcome.NEEDS_ATTENTION;
			}
			default -> {
				return ClosureOutcome.UNCHANGED;
			}
		}
	}

	/** Staff must look at this one (for example it was confirmed on a reservation that has ended). Idempotent. */
	public void flagAttention(String why, Instant now) {
		if (!requiresAttention) {
			this.requiresAttention = true;
			this.attentionReason = why;
			touch(now);
		}
	}

	private void requireDecidable(String verb) {
		if (!status.awaitingDecision()) {
			throw new DomainRuleViolation("invalid_status", "A payment cannot be " + verb + " while it is " + status);
		}
	}

	private static String requireReason(String why) {
		if (why == null || why.isBlank()) {
			throw new DomainRuleViolation("reason_required", "A reason is required");
		}
		var stripped = why.strip();
		if (stripped.length() > MAX_REASON) {
			throw new DomainRuleViolation("reason_too_long", "The reason is too long");
		}
		return stripped;
	}

	private void touch(Instant now) {
		this.updatedAt = now;
	}

	public UUID id() { return id; }
	public UUID reservationId() { return reservationId; }
	public PaymentMethod method() { return method; }
	public Money expected() { return expected; }
	public String recipientPhone() { return recipientPhone; }
	public ManualPaymentStatus status() { return status; }
	public boolean resubmissionAllowed() { return resubmissionAllowed; }
	public int receiptCount() { return receiptCount; }
	public UUID currentReceiptId() { return currentReceiptId; }
	public String reason() { return reason; }
	public UUID reviewStartedBy() { return reviewStartedBy; }
	public Instant reviewStartedAt() { return reviewStartedAt; }
	public UUID decidedBy() { return decidedBy; }
	public Instant decidedAt() { return decidedAt; }
	public Money verified() { return verified; }
	public UUID ledgerPaymentId() { return ledgerPaymentId; }
	public boolean requiresAttention() { return requiresAttention; }
	public String attentionReason() { return attentionReason; }
	public long version() { return version; }
	public Instant createdAt() { return createdAt; }
	public Instant updatedAt() { return updatedAt; }
}
