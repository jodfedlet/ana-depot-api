package com.anadepot.core.payment.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Where accepted payment receipts live: a PRIVATE bucket, separate from the public product-image bucket. There is no public URL. Only the backend writes here; someone who
 * passed the ownership or staff check gets a short-lived presigned download of one receipt.
 */
public interface ReceiptStorage {

	/** False when no private receipts bucket is configured: nothing that needs a receipt may be offered. */
	boolean configured();

	void put(String objectKey, byte[] body, String contentType);

	/** Idempotent. */
	void delete(String objectKey);

	/** A temporary GET of one stored receipt, served as {@code contentType} and never cached; empty if the object does not exist. The URL is a secret: never log it. */
	Optional<PresignedDownload> presignDownload(String objectKey, String contentType, String fileName, Duration ttl);

	record PresignedDownload(String url, Instant expiresAt) {

		@Override
		public String toString() {
			return "PresignedDownload[expiresAt=" + expiresAt + "]";
		}
	}
}
