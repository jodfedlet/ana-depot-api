package com.anadepot.core.catalog.model;

import java.time.Instant;
import java.util.UUID;

/**
 * The server's record of "this person may upload ONE temporary object, with this key, of this type, up to this size, until this time".
 * The client never chooses a key. {@code objectKey} is the temporary object in private storage; {@code publishedKey} is the public image the server wrote after verifying it.
 */
public record UploadIntent(UUID id, UUID productId, String objectKey, String declaredContentType, long maxBytes, UploadStatus status,
		Instant expiresAt, UUID requestedBy, Long verifiedSize, String verifiedContentType, Instant createdAt, Instant completedAt, String publishedKey) {

	public UploadIntent with(UploadStatus next, Long size, String contentType, Instant at) {
		return new UploadIntent(id, productId, objectKey, declaredContentType, maxBytes, next, expiresAt, requestedBy, size, contentType, createdAt, at, publishedKey);
	}

	/**
	 * The public key of a VERIFIED upload. An API instance from before private staging (a rolling release, or a rollback) verifies without recording {@code publishedKey}:
	 * its {@code objectKey} is then the published object.
	 */
	public String imageKey() {
		return publishedKey != null ? publishedKey : objectKey;
	}

	public UploadIntent publishedAs(String key, long size, String contentType, Instant at) {
		return new UploadIntent(id, productId, objectKey, declaredContentType, maxBytes, UploadStatus.VERIFIED, expiresAt, requestedBy, size, contentType, createdAt, at, key);
	}
}
