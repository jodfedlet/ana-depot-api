package com.anadepot.core.payment.repository;

import com.anadepot.core.payment.model.StaffAlert;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.PageResult;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface StaffAlertRepository {

	/** One alert per business fact: returns false (and writes nothing) when the dedupe key already exists. */
	boolean insertIfAbsent(StaffAlert alert);

	PageResult<StaffAlert> page(Collection<StaffAlert.Audience> audiences, boolean onlyOpen, PageRequest page);

	long countOpen(Collection<StaffAlert.Audience> audiences);

	Optional<StaffAlert> find(UUID id);

	/** Marks one alert acknowledged (idempotent: the first acknowledgement wins). */
	void acknowledge(UUID id, UUID by, Instant at);

	int acknowledgeAll(Collection<StaffAlert.Audience> audiences, UUID by, Instant at);
}
