package com.anadepot.core.catalog.service;

import com.anadepot.core.catalog.model.UploadIntent;
import com.anadepot.core.catalog.repository.ObjectStorage;
import com.anadepot.core.shared.Actor;
import java.util.UUID;

/**
 * Product image upload lifecycle: request (validate, create intent, presign into PRIVATE storage) -> client PUTs there -> complete (verify the stored bytes, publish a
 * sanitized copy under a new public key, attach it to the product, delete the temporary object) -> abandoned and left-over temporary objects are cleaned up. Which staff may do this is an
 * authorization concern decided at the API boundary; this service only requires an identified actor.
 */
public interface UploadService {

	/** {@code upload} is null when the request is a repeat of one whose upload has already been completed: there is nothing left to send. */
	record Ticket(UploadIntent intent, ObjectStorage.PresignedUpload upload) {
	}

	Ticket requestProductImage(UUID productId, String contentType, long declaredSize, Actor actor, String idempotencyKey);

	/** Verifies size, content type and file signature of what was ACTUALLY uploaded, then publishes and attaches a sanitized copy. Repeatable. */
	UploadIntent completeProductImage(UUID intentId, Actor actor);

	/** Same, but only if the upload was requested for THIS product; an upload of another product looks exactly like a missing one and nothing is attached. */
	UploadIntent completeProductImage(UUID productId, UUID intentId, Actor actor);

	/** Marks stale unfinished intents EXPIRED and deletes temporary objects whose upload URL can no longer be used. Idempotent and safe to run on every instance. @return number expired. */
	int expireAbandoned();
}
