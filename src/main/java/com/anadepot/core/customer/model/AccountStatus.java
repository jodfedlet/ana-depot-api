package com.anadepot.core.customer.model;

/**
 * What the STORE decides about a signed-in person's account (the identity provider only proves who they are). A suspended account keeps its sign-in but the API refuses every
 * account feature to it (profile, own reservations, preferences, reserving while signed in, team access); the person still sees why through {@code GET /api/v1/me}.
 */
public enum AccountStatus {
	ACTIVE, SUSPENDED
}
