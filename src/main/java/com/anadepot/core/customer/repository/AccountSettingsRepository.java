package com.anadepot.core.customer.repository;

import com.anadepot.core.customer.model.AccountSettings;
import com.anadepot.core.customer.model.AccountStatus;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface AccountSettingsRepository {

	/** The stored account of this identity-provider user; empty when they never changed anything (= {@link AccountSettings#defaults}). */
	Optional<AccountSettings> find(UUID userId);

	/** Only the status, for the per-request authorization check (one indexed read; absent = ACTIVE). */
	AccountStatus status(UUID userId);

	/** Statuses of several users at once (staff lists); users without a row are absent from the map. */
	Map<UUID, AccountStatus> statuses(Collection<UUID> userIds);

	AccountSettings save(AccountSettings settings);
}
