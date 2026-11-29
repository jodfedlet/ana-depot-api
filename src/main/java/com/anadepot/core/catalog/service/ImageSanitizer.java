package com.anadepot.core.catalog.service;

/**
 * Turns an uploaded product image into the only bytes the store will keep: decoded, within the size limits, re-encoded
 * without camera metadata. The original object is replaced. A problem code means the upload must be rejected.
 */
public interface ImageSanitizer {

	Result sanitize(String objectKey, long maxBytes);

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
