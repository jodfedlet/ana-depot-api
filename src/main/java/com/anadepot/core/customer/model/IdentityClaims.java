package com.anadepot.core.customer.model;

import com.anadepot.core.staff.model.StaffRole;
import java.time.Instant;
import java.util.UUID;

/**
 * The facts about a person taken from a VERIFIED identity-provider token (or the provider's admin API): the immutable user id, the address, the display name (display only) and
 * the staff role the provider's TRUSTED metadata grants ({@code null} = none). {@code issuedAt} orders this statement against newer decisions. {@code welcome} = this is a real
 * sign-in, so a person never welcomed before is welcomed now; provisioning (the development bootstrap) records the account without welcoming.
 */
public record IdentityClaims(UUID userId, String email, String displayName, StaffRole trustedRole, Instant issuedAt, boolean welcome) {

	@Override
	public String toString() {
		return "IdentityClaims[" + userId + ", role=" + trustedRole + "]";
	}
}
