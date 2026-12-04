package com.anadepot.core.catalog.service;

/**
 * Turns an uploaded product image into the only bytes the store will publish: decoded, within the size limits, re-encoded without camera metadata. It stores nothing.
 * A problem code means the upload must be rejected.
 */
public interface ImageSanitizer {

	Result sanitize(byte[] original, long maxBytes);

	record Result(String problem, byte[] body, String contentType) {

		public static Result ok(byte[] body, String contentType) {
			return new Result(null, body, contentType);
		}

		public static Result reject(String problem) {
			return new Result(problem, null, null);
		}

		public boolean ok() {
			return problem == null;
		}
	}
}
