package com.anadepot.core.catalog.repository;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * Port to the PUBLIC product-image bucket (Cloudflare R2, ADR 0014). Only the backend writes here, and only bytes it has verified and re-encoded: there is deliberately
 * no presigned upload into this bucket. Browser uploads go to {@link StagingStorage}. Provider SDKs live in infrastructure only.
 */
public interface ObjectStorage {

	/** What is actually stored under the key (size, content type, first bytes), or empty if nothing is there. */
	Optional<StoredObject> inspect(String objectKey, int headBytes);

	/** The whole object, or empty if nothing is there. Callers enforce the size limit before reading. */
	Optional<byte[]> read(String objectKey);

	void put(String objectKey, byte[] body, String contentType);

	/** Idempotent: deleting a missing object is not an error. */
	void delete(String objectKey);

	String publicUrl(String objectKey);

	/** {@code url} is a temporary secret: it is returned to the authorized caller and never stored or logged. */
	record PresignedUpload(String url, String method, Map<String, String> headers, Instant expiresAt) {

		@Override
		public String toString() {
			return "PresignedUpload[" + method + ", expiresAt=" + expiresAt + "]";
		}
	}

	record StoredObject(long size, String contentType, byte[] head) {
	}
}
