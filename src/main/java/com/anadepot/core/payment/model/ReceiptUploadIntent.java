package com.anadepot.core.payment.model;

import com.anadepot.core.catalog.model.UploadStatus;
import java.time.Instant;
import java.util.UUID;

/**
 * The server's record of "the owner of this reservation may upload ONE receipt, to this temporary private key, of this type and size, until this time". It can be completed
 * once: VERIFIED names the receipt it became. The client never chooses a key and never sends one back.
 */
public record ReceiptUploadIntent(UUID id, UUID manualPaymentId, UUID reservationId, String stagingKey, String declaredContentType, long declaredSize, UploadStatus status,
		Instant expiresAt, UUID receiptId, Instant createdAt, Instant completedAt) {

	public ReceiptUploadIntent completed(UUID receipt, Instant at) {
		return new ReceiptUploadIntent(id, manualPaymentId, reservationId, stagingKey, declaredContentType, declaredSize, UploadStatus.VERIFIED, expiresAt, receipt, createdAt, at);
	}

	public ReceiptUploadIntent closed(UploadStatus next, Instant at) {
		return new ReceiptUploadIntent(id, manualPaymentId, reservationId, stagingKey, declaredContentType, declaredSize, next, expiresAt, null, createdAt, at);
	}
}
