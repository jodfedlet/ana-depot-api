package com.anadepot.core.delivery.repository;

import com.anadepot.core.delivery.model.DeliveryZone;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface DeliveryZoneRepository {

	/** Every zone, by name. */
	List<DeliveryZone> findAll();

	Optional<DeliveryZone> find(UUID id);

	/** Saves a new zone ({@code expectedVersion} null) or replaces one read at {@code expectedVersion}; 409 {@code concurrent_update} otherwise. */
	DeliveryZone save(DeliveryZone zone, Long expectedVersion);

	void delete(UUID id, long expectedVersion);

	/** Serialises zone writes until the transaction ends, so two administrators cannot give one place to two zones. */
	void lockZones();

	/** Orders per zone: how many are still open and how many were ever placed. */
	Map<UUID, OrderCount> orderCounts();

	record OrderCount(long open, long total) {
	}
}
