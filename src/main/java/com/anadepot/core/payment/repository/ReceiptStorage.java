package com.anadepot.core.payment.repository;

import java.util.Optional;

/**
 * Where payment receipts live: a PRIVATE bucket, separate from the public product-image bucket. There is deliberately no public URL and no presigned download here: a receipt is only
 * ever read by the backend and streamed to someone who passed the ownership or staff check.
 */
public interface ReceiptStorage {

	/** False when no private receipts bucket is configured: nothing that needs a receipt may be offered. */
	boolean configured();

	void put(String objectKey, byte[] body, String contentType);

	Optional<byte[]> read(String objectKey);

	/** Idempotent. */
	void delete(String objectKey);
}
