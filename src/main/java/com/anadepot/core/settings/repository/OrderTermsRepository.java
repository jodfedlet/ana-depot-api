package com.anadepot.core.settings.repository;

import com.anadepot.core.settings.model.OrderTerms;
import java.util.Optional;

public interface OrderTermsRepository {

	/** What the owner published; empty when nothing was (the configuration default then applies). */
	Optional<OrderTerms> find();

	/** Publishes with the optimistic version the editor loaded (null = nothing published yet); {@code concurrent_update} otherwise. */
	OrderTerms save(OrderTerms terms, Long expectedVersion, java.time.Instant at, java.util.UUID by);

	/** Unpublishes (same optimistic rule). */
	void delete(Long expectedVersion);
}
