package com.anadepot.infra.security;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Administrator roles managed in the sign-in provider's dashboard ({@code docs/auth.md}, "Administrators managed in Supabase"). Synchronization of the trusted role list
 * ({@code app_metadata.roles}) of every VERIFIED token is always on: it is the authentication workflow, not an option.
 *
 * {@code webhookSecret}: the shared secret the provider's database webhook sends in the {@code X-Webhook-Secret} header; at least 32 characters; empty = the webhook endpoint does not
 * exist (404) and only the per-request synchronization works. It is a secret, not a switch: it comes from the environment, never from the repository.
 */
@ConfigurationProperties(prefix = "ana.identity-sync")
public record IdentitySyncProperties(@DefaultValue("") String webhookSecret) {

	public static final int MIN_SECRET_LENGTH = 32;

	public boolean webhookConfigured() {
		return webhookSecret != null && webhookSecret.strip().length() >= MIN_SECRET_LENGTH;
	}

	@Override
	public String toString() {
		return "IdentitySyncProperties[webhookSecret=" + (webhookConfigured() ? "set" : "unset") + "]";
	}
}
