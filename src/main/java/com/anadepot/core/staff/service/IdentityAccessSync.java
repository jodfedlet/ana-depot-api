package com.anadepot.core.staff.service;

import com.anadepot.core.staff.model.IdentityAccess;

/**
 * Makes the store's own staff records agree with the identity provider's trusted administrator role. The API stays the source of truth for WHAT a staff member may do (the role's
 * permissions); the identity provider only says WHO holds which role.
 *
 * Idempotent and safe to retry or replay: every call converges to the state described, and a message older than the newest one already applied is ignored.
 */
public interface IdentityAccessSync {

	IdentityAccess.Outcome apply(IdentityAccess access);
}
