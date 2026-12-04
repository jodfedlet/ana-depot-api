package com.anadepot.core.catalog.repository;

import com.anadepot.core.catalog.model.UploadIntent;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface UploadIntentRepository {

	UploadIntent save(UploadIntent intent);

	Optional<UploadIntent> findById(UUID id);

	/** Loads holding a row lock: two simultaneous completions of one upload are serialised. */
	Optional<UploadIntent> findByIdForUpdate(UUID id);

	/** REQUESTED intents whose expiry is before {@code cutoff}. */
	List<UploadIntent> findStaleRequested(Instant cutoff);

	/** Finished intents (any status but REQUESTED) whose temporary object has not been confirmed deleted since their upload URL expired before {@code cutoff}. */
	List<UploadIntent> findUndeletedTemporaries(Instant cutoff);

	void markTemporaryDeleted(UUID id, Instant at);
}
