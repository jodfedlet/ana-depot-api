package com.anadepot.core.payment.model;

/**
 * Where a MonCash / NatCash payment stands. It is separate from the reservation status: a rejected payment never cancels a reservation. "Not required" (reservation only / pay later)
 * has no row at all and is reported by the API as {@code NOT_REQUIRED}.
 */
public enum ManualPaymentStatus {
	/** Instructions were issued; the customer has not submitted a receipt yet. */
	AWAITING_PAYMENT,
	/** A receipt is waiting for staff. Submitting a receipt is NOT a payment confirmation. */
	RECEIPT_SUBMITTED,
	/** A staff member took the receipt for review. */
	UNDER_REVIEW,
	/** A staff member verified the receipt and the money is in the ledger. Final. */
	CONFIRMED,
	/** Staff refused the receipt, with a reason. The customer may submit another one only when staff allowed it. */
	REJECTED,
	/** Staff asked for a corrected receipt. */
	RESUBMISSION_REQUIRED,
	/** The reservation ended before the payment was confirmed. Final. */
	CANCELLED;

	/** A receipt is waiting for a staff decision. */
	public boolean awaitingDecision() {
		return this == RECEIPT_SUBMITTED || this == UNDER_REVIEW;
	}

	public boolean isFinal() {
		return this == CONFIRMED || this == CANCELLED;
	}
}
