package com.anadepot.core.staff.model;

import java.time.Instant;
import java.util.UUID;

/**
 * What the identity provider says, through a CHANNEL THE STORE TRUSTS (a verified token's server-controlled metadata, or an authenticated server-to-server notification), about one
 * person's access: the staff role it grants (null = none), whether the identity is disabled or deleted, and when this was true ({@code asOf}; null = now).
 * User-editable data never reaches this type.
 */
public record IdentityAccess(UUID userId, StaffRole role, boolean disabled, boolean deleted, boolean accountStateKnown, Instant asOf) {

	/**
	 * From a verified access token: it knows the role list, but NOTHING about bans, so it can never lift a suspension ({@code accountStateKnown} is false) and it carries
	 * no disabled/deleted flag. {@code issuedAt} is when the token was issued.
	 */
	public static IdentityAccess fromToken(UUID userId, StaffRole role, Instant issuedAt) {
		return new IdentityAccess(userId, role, false, false, false, issuedAt);
	}

	/** From an authenticated notification of the identity provider about the user record: the full picture, including whether the user is disabled or deleted. */
	public static IdentityAccess fromEvent(UUID userId, StaffRole role, boolean disabled, boolean deleted, Instant at) {
		return new IdentityAccess(userId, role, disabled, deleted, true, at);
	}

	public boolean revoked() {
		return disabled || deleted;
	}

	public enum Outcome {
		/** The person became staff (a row was created or reactivated). */
		GRANTED,
		/** The role of an existing identity-managed member changed. */
		ROLE_CHANGED,
		/** Staff access was withdrawn. */
		REVOKED,
		/** Nothing to change: already as the identity provider says (or a member managed in this application, which synchronization never touches). */
		UNCHANGED,
		/** Older than the newest decision already applied: ignored, so a late or replayed message can never undo a newer decision. */
		STALE
	}
}
