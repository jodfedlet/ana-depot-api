package com.anadepot.core.staff.model;

import java.time.Instant;
import java.util.UUID;

/**
 * A person who works for the store, with one of the three fixed roles ({@link StaffRole}). {@code note} is what the inviter wrote.
 *
 * {@code externallyManaged}: the row is created and kept up to date by the synchronization of the identity provider's trusted administrator role, so the Team page must not
 * change it (the next synchronization would undo the change). {@code identitySyncedAt}: the time of the newest change that synchronization applied (see {@code IdentityAccessSync}).
 */
public record StaffMember(UUID userId, boolean active, StaffRole role, UUID grantedBy, Instant grantedAt, String note, UUID updatedBy, Instant updatedAt, boolean externallyManaged, Instant identitySyncedAt) {

	/** A member managed in this application (the first administrator, an invitation, the Team page). */
	public StaffMember(UUID userId, boolean active, StaffRole role, UUID grantedBy, Instant grantedAt, String note, UUID updatedBy, Instant updatedAt) {
		this(userId, active, role, grantedBy, grantedAt, note, updatedBy, updatedAt, false, null);
	}

	public StaffMember withActive(boolean active, UUID by, Instant at) {
		return new StaffMember(userId, active, role, grantedBy, grantedAt, note, by, at, externallyManaged, identitySyncedAt);
	}

	public StaffMember withRole(StaffRole role, UUID by, Instant at) {
		return new StaffMember(userId, active, role, grantedBy, grantedAt, note, by, at, externallyManaged, identitySyncedAt);
	}

	/** Reactivation through a new invitation: active again with the role that invitation carries. */
	public StaffMember rejoined(StaffRole role, UUID by, Instant at) {
		return new StaffMember(userId, true, role, grantedBy, grantedAt, note, by, at, externallyManaged, identitySyncedAt);
	}

	/** The synchronization's decision about this row: active or not, with which role, as of {@code asOf}. */
	public StaffMember synchronizedTo(boolean active, StaffRole role, Instant asOf, Instant now) {
		return new StaffMember(userId, active, role, grantedBy, grantedAt, note, null, now, true, asOf);
	}
}
