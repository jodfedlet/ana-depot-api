package com.anadepot.core.payment.model;

import com.anadepot.core.shared.Actor;
import java.time.Instant;
import java.util.UUID;

/**
 * One submitted receipt. {@code storageKey} is the object key in the PRIVATE receipts bucket: it never leaves the backend (no DTO has a field for it); the file is only served through an
 * authorized endpoint. {@code sha256} detects the same file being submitted twice.
 */
public record ManualPaymentReceipt(UUID id, UUID manualPaymentId, int sequence, String storageKey, String contentType, long sizeBytes, String sha256, Instant submittedAt, Actor submittedBy) {

	@Override
	public String toString() {
		return "ManualPaymentReceipt[" + id + ", #" + sequence + "]";
	}
}
