package com.anadepot.core.payment.repository;

import com.anadepot.core.payment.model.ReceiptUploadIntent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ReceiptUploadRepository {

	ReceiptUploadIntent save(ReceiptUploadIntent intent);

	Optional<ReceiptUploadIntent> findById(UUID id);

	/** Loads holding a row lock (always taken AFTER the reservation and payment locks). */
	Optional<ReceiptUploadIntent> findByIdForUpdate(UUID id);

	/** REQUESTED intents whose expiry is before {@code cutoff}. */
	List<ReceiptUploadIntent> findStaleRequested(Instant cutoff);

	/** Finished intents whose temporary object has not been confirmed deleted since their upload URL expired before {@code cutoff}. */
	List<ReceiptUploadIntent> findUndeletedTemporaries(Instant cutoff);

	void markTemporaryDeleted(UUID id, Instant at);
}
