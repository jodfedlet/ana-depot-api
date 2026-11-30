package com.anadepot.core.payment.model;

/** What happened to a manual payment (the append-only verification history). */
public enum ManualPaymentEventType {
	INSTRUCTIONS_ISSUED, RECEIPT_SUBMITTED, RECEIPT_VIEWED, REVIEW_STARTED, CONFIRMED, REJECTED, RESUBMISSION_REQUESTED, CANCELLED, ATTENTION_FLAGGED
}
