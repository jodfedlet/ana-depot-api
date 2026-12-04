package com.anadepot.core.catalog.repository;

import java.time.Duration;
import java.util.Optional;

/**
 * Port to the PRIVATE bucket every browser upload lands in first (product images and payment receipts). Nothing in it is public or trusted: the backend reads an
 * object, verifies it, writes what it keeps under a new key elsewhere and deletes the temporary one. The browser uploads directly with a short-lived presigned URL
 * (which can be used again until it expires, so a temporary object may change at any time); permanent credentials never leave the backend.
 */
public interface StagingStorage {

	/** False when no private bucket is configured: uploads are then refused. */
	boolean configured();

	/** A URL that allows PUT of {@code objectKey} with {@code contentType} and exactly {@code sizeBytes} bytes, valid for {@code ttl}. */
	ObjectStorage.PresignedUpload presignPut(String objectKey, String contentType, long sizeBytes, Duration ttl);

	Optional<ObjectStorage.StoredObject> inspect(String objectKey, int headBytes);

	/** The whole object, or empty if nothing is there. Callers check the size with {@link #inspect} first. */
	Optional<byte[]> read(String objectKey);

	/** Idempotent. */
	void delete(String objectKey);
}
