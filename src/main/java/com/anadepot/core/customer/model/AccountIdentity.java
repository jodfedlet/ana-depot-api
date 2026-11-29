package com.anadepot.core.customer.model;

import java.time.Instant;
import java.util.UUID;

/**
 * What the identity provider told us about one person, kept next to their {@link AccountSettings}: the address of the verified token, the display name (DISPLAY ONLY) and when they
 * were welcomed. {@code userId} is the provider's immutable user id; the address may change and is never an identity. Personal data: never printed.
 */
public record AccountIdentity(UUID userId, String email, String displayName, Instant onboardedAt, String preferredLocale) {

	@Override
	public String toString() {
		return "AccountIdentity[" + userId + "]";
	}
}
