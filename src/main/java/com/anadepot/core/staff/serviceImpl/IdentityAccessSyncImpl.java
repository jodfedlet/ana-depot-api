package com.anadepot.core.staff.serviceImpl;

import com.anadepot.core.customer.model.AccountSettings;
import com.anadepot.core.customer.model.AccountStatus;
import com.anadepot.core.customer.repository.AccountSettingsRepository;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.TransactionBoundary;
import com.anadepot.core.staff.model.IdentityAccess;
import com.anadepot.core.staff.model.IdentityAccess.Outcome;
import com.anadepot.core.staff.model.StaffMember;
import com.anadepot.core.staff.repository.StaffRepository;
import com.anadepot.core.staff.service.IdentityAccessSync;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Rules:
 * <ul>
 * <li>A member created in this application ({@code externallyManaged == false}) is NEVER changed by a role message: the Team page owns it. (An owner who removed someone there is not
 * overruled by a role that is still set at the identity provider.)</li>
 * <li>A person the identity provider grants a role to, and who has no row, becomes an identity-managed member with that role. A removed or demoted role is applied to identity-managed rows only.</li>
 * <li>A DISABLED or DELETED identity loses staff access whoever created the row, and its application account is suspended by the system (so every other request is refused too). Re-enabling
 * (an event that knows the account state; a token never does) lifts only that system suspension, never one a team member decided, and gives staff access back only to identity-managed rows that still carry the role.</li>
 * <li>Messages older than the newest decision already applied to a row are ignored.</li>
 * </ul>
 */
public class IdentityAccessSyncImpl implements IdentityAccessSync {

	private final StaffRepository staff;
	private final AccountSettingsRepository accounts;
	private final AuditRecorder audit;
	private final TransactionBoundary tx;
	private final Clock clock;

	public IdentityAccessSyncImpl(StaffRepository staff, AccountSettingsRepository accounts, AuditRecorder audit, TransactionBoundary tx, Clock clock) {
		this.staff = staff;
		this.accounts = accounts;
		this.audit = audit;
		this.tx = tx;
		this.clock = clock;
	}

	@Override
	public Outcome apply(IdentityAccess access) {
		return tx.inTransaction(() -> doApply(access));
	}

	private Outcome doApply(IdentityAccess access) {
		var now = clock.instant();
		// stored timestamps have microsecond precision (and are ROUNDED by the database): compare at that precision, or an exact redelivery would look older than itself
		var asOf = (access.asOf() == null ? now : access.asOf()).truncatedTo(ChronoUnit.MICROS);
		var member = staff.findMember(access.userId()).orElse(null);
		if (!access.deleted() && member != null && member.identitySyncedAt() != null && asOf.isBefore(member.identitySyncedAt())) {
			return Outcome.STALE;   // a deletion is final and is never "older"
		}
		if (access.revoked()) {
			return revokeIdentity(access, member, asOf, now);
		}
		if (access.accountStateKnown()) {
			liftSystemSuspension(access, now);
		}
		if (access.role() == null) {
			return member != null && member.externallyManaged() && member.active() ? withdraw(member, asOf, now) : Outcome.UNCHANGED;
		}
		if (member == null) {
			ensureAccount(access);
			var created = new StaffMember(access.userId(), true, access.role(), null, now, "role from the identity provider", null, now, true, asOf);
			staff.saveMember(created);
			record("STAFF_GRANTED_BY_IDENTITY", access, Map.of(), details(true, access.role().name()));
			return Outcome.GRANTED;
		}
		if (!member.externallyManaged()) {
			return Outcome.UNCHANGED;
		}
		if (member.active() && member.role() == access.role()) {
			return Outcome.UNCHANGED;
		}
		var wasActive = member.active();
		if (!wasActive) {
			ensureAccount(access);
		}
		staff.saveMember(member.synchronizedTo(true, access.role(), asOf, now));
		record(wasActive ? "STAFF_ROLE_CHANGED_BY_IDENTITY" : "STAFF_GRANTED_BY_IDENTITY", access, details(wasActive, member.role().name()), details(true, access.role().name()));
		return wasActive ? Outcome.ROLE_CHANGED : Outcome.GRANTED;
	}

	private Outcome withdraw(StaffMember member, Instant asOf, Instant now) {
		staff.saveMember(member.synchronizedTo(false, member.role(), asOf, now));
		audit.record(AuditEvent.of("STAFF_REVOKED_BY_IDENTITY", "staff_member", member.userId(), Actor.system(), details(true, member.role().name()), details(false, member.role().name()), "role removed at the identity provider"));
		return Outcome.REVOKED;
	}

	private Outcome revokeIdentity(IdentityAccess access, StaffMember member, Instant asOf, Instant now) {
		var changed = false;
		if (member != null && member.active()) {
			staff.saveMember(member.synchronizedTo(false, member.role(), member.externallyManaged() ? asOf : member.identitySyncedAt(), now));
			audit.record(AuditEvent.of("STAFF_REVOKED_BY_IDENTITY", "staff_member", member.userId(), Actor.system(), details(true, member.role().name()), details(false, member.role().name()),
					access.deleted() ? "identity deleted" : "identity disabled"));
			changed = true;
		}
		var settings = accounts.find(access.userId()).orElseGet(() -> AccountSettings.defaults(access.userId()));
		if (settings.status() != AccountStatus.SUSPENDED) {
			accounts.save(settings.withStatus(AccountStatus.SUSPENDED, null, now));
			changed = true;
		}
		return changed ? Outcome.REVOKED : Outcome.UNCHANGED;
	}

	/** Only a suspension the SYSTEM made (no team member behind it) is lifted when the identity is enabled again. */
	private void liftSystemSuspension(IdentityAccess access, Instant now) {
		var settings = accounts.find(access.userId()).orElse(null);
		if (settings != null && settings.status() == AccountStatus.SUSPENDED && settings.statusChangedBy() == null) {
			accounts.save(settings.withStatus(AccountStatus.ACTIVE, null, now));
		}
	}

	/** First time we see this person as staff: they get their application account row (preferences and status live there). */
	private void ensureAccount(IdentityAccess access) {
		if (accounts.find(access.userId()).isEmpty()) {
			accounts.save(AccountSettings.defaults(access.userId()));
		}
	}

	private void record(String action, IdentityAccess access, Map<String, Object> previous, Map<String, Object> current) {
		audit.record(AuditEvent.of(action, "staff_member", access.userId(), Actor.system(), previous, current, "role from the identity provider"));
	}

	private static Map<String, Object> details(boolean active, String role) {
		var m = new LinkedHashMap<String, Object>();
		m.put("active", active);
		m.put("role", role);
		return m;
	}
}
