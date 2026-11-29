package com.anadepot.core.customer.service;

import com.anadepot.core.customer.model.AccountIdentity;
import com.anadepot.core.customer.model.IdentityClaims;
import com.anadepot.core.staff.model.StaffRole;

/**
 * THE one way a person known to the identity provider becomes (and stays) a person of this application: used by every authenticated request, by the development bootstrap and by
 * any future administrative workflow. Idempotent and safe under concurrent calls for the same person: the immutable provider user id is the only identity, an address change updates
 * the same account, the staff role is converged to the provider's trusted role (grants, changes AND removals), and the welcome message is queued exactly once.
 */
public interface UserSynchronizer {

	/** {@code role}: the staff role in force after the synchronization (empty for a customer). {@code created}: the account did not exist before. {@code welcomed}: the welcome message was queued by THIS call. */
	record Result(AccountIdentity account, StaffRole role, boolean created, boolean welcomed) {
	}

	Result synchronize(IdentityClaims claims);
}
