package com.anadepot.core.customer.repository;

import com.anadepot.core.customer.model.AccountIdentity;
import java.util.Optional;
import java.util.UUID;

/** The identity-provider facts stored on the application account ({@code user_accounts}). Creating the account is part of saving it. */
public interface AccountIdentityRepository {

	Optional<AccountIdentity> find(UUID userId);

	/** Locks the row for the rest of the transaction: two simultaneous synchronizations of one person are serialized. */
	Optional<AccountIdentity> findForUpdate(UUID userId);

	/** Creates the account (ACTIVE, no preferences) or updates the identity facts of the existing one; status and preferences are never touched. */
	AccountIdentity save(AccountIdentity identity);
}
