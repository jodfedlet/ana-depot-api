package com.anadepot.core.catalog.service;

/**
 * Turns an uploaded product image into the only bytes the store will keep: decoded, within the size limits, re-encoded
 * without camera metadata. A problem code means the upload must be rejected, except {@code image_processing_busy}, which means "try again".
 */
public interface ImageSanitizer {

	/** Reads {@code sourceKey}, validates and re-encodes it, and writes the result to {@code targetKey}. {@code sourceKey} is left as it was. */
	Result sanitize(String sourceKey, String targetKey, long maxBytes);

	/** Re-encodes in place. */
	default Result sanitize(String objectKey, long maxBytes) {
		return sanitize(objectKey, objectKey, maxBytes);
	}

	record Result(String problem, long size, String contentType) {

		public static Result ok(long size, String contentType) {
			return new Result(null, size, contentType);
		}

		public static Result reject(String problem) {
			return new Result(problem, 0, null);
		}

		public boolean ok() {
			return problem == null;
		}
	}
}
