package com.anadepot.core.customer.serviceImpl;

import com.anadepot.core.customer.model.AccountIdentity;
import com.anadepot.core.customer.model.IdentityClaims;
import com.anadepot.core.customer.repository.AccountIdentityRepository;
import com.anadepot.core.customer.service.UserSynchronizer;
import com.anadepot.core.notification.model.EmailAddress;
import com.anadepot.core.notification.model.NotificationRequest;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.notification.service.NotificationRecorder;
import com.anadepot.core.shared.TransactionBoundary;
import com.anadepot.core.staff.model.IdentityAccess;
import com.anadepot.core.staff.model.StaffMember;
import com.anadepot.core.staff.model.StaffRole;
import com.anadepot.core.staff.repository.StaffRepository;
import com.anadepot.core.staff.service.IdentityAccessSync;
import java.time.Clock;
import java.util.Objects;

/**
 * Steps, in order, for one person (all of them idempotent):
 * <ol>
 * <li><b>Account</b>: found by the immutable provider user id (never by address). Missing = created; a changed address or name updates the SAME account. Nothing is written when nothing
 * changed, so the common request costs reads only. The account row is locked while it is written, so two simultaneous first sign-ins serialize and one of them is the creator.</li>
 * <li><b>Roles</b>: {@link IdentityAccessSync} converges the staff membership to the provider's TRUSTED role (grant, change and removal; unknown role names never reach this point).</li>
 * <li><b>Welcome</b>: only for a real sign-in of a person never welcomed; the marker and the queued message commit together, and the message also has a per-person dedupe key.</li>
 * </ol>
 * A person suspended by the store is still synchronized (their account stays suspended; synchronization never lifts it).
 */
public class UserSynchronizerImpl implements UserSynchronizer {

	private static final int MAX_NAME = 200;

	private final AccountIdentityRepository accounts;
	private final IdentityAccessSync roles;
	private final StaffRepository staff;
	private final NotificationRecorder notifications;
	private final TransactionBoundary tx;
	private final Clock clock;

	public UserSynchronizerImpl(AccountIdentityRepository accounts, IdentityAccessSync roles, StaffRepository staff, NotificationRecorder notifications, TransactionBoundary tx, Clock clock) {
		this.accounts = accounts;
		this.roles = roles;
		this.staff = staff;
		this.notifications = notifications;
		this.tx = tx;
		this.clock = clock;
	}

	@Override
	public Result synchronize(IdentityClaims claims) {
		if (claims == null || claims.userId() == null) {
			throw new IllegalArgumentException("a user id is required");
		}
		var email = EmailAddress.isValid(claims.email()) ? EmailAddress.normalize(claims.email()) : null;
		var name = cleanName(claims.displayName());
		var existing = accounts.find(claims.userId()).orElse(null);
		var needsWrite = existing == null || (email != null && !Objects.equals(existing.email(), email)) || (name != null && !Objects.equals(existing.displayName(), name))
				|| (claims.welcome() && existing.onboardedAt() == null);
		if (needsWrite) {
			return writeWithOneRetry(claims, email, name);
		}
		return new Result(existing, convergeRole(claims), false, false);
	}

	/**
	 * Two simultaneous first requests may both try to create the account: the loser's transaction fails on the primary key and is repeated once, when it sees the winner's row. Anything
	 * that still fails is the caller's to handle (the request then proceeds with what OUR tables say).
	 */
	private Result writeWithOneRetry(IdentityClaims claims, String email, String name) {
		try {
			return tx.inTransaction(() -> write(claims, email, name));
		} catch (RuntimeException first) {
			return tx.inTransaction(() -> write(claims, email, name));
		}
	}

	private Result write(IdentityClaims claims, String email, String name) {
		var locked = accounts.findForUpdate(claims.userId());
		var created = locked.isEmpty();
		var current = locked.orElse(new AccountIdentity(claims.userId(), null, null, null, null));
		var next = new AccountIdentity(claims.userId(), email != null ? email : current.email(), name != null ? name : current.displayName(), current.onboardedAt(), current.preferredLocale());
		var role = convergeRole(claims);
		var welcomed = false;
		if (claims.welcome() && next.onboardedAt() == null) {
			var type = welcomeType(role);
			if (next.email() != null) {
				notifications.record(NotificationRequest.account(type, claims.userId(), locale(next), next.email()));
				welcomed = true;
			}
			next = new AccountIdentity(next.userId(), next.email(), next.displayName(), clock.instant(), next.preferredLocale());   // also without an address: nobody is welcomed later by surprise
		}
		var saved = created || !next.equals(current) ? accounts.save(next) : current;
		return new Result(saved, role, created, welcomed);
	}

	/** The staff role in force after converging to the provider's trusted role. */
	private StaffRole convergeRole(IdentityClaims claims) {
		roles.apply(IdentityAccess.fromToken(claims.userId(), claims.trustedRole(), claims.issuedAt()));
		return staff.findMember(claims.userId()).filter(StaffMember::active).map(StaffMember::role).orElse(null);
	}

	private static NotificationType welcomeType(StaffRole role) {
		if (role == null) {
			return NotificationType.CUSTOMER_WELCOME;
		}
		return role == StaffRole.OWNER || role == StaffRole.ADMIN ? NotificationType.ADMIN_WELCOME : NotificationType.STAFF_WELCOME;
	}

	/** The person's language, or the default (French) when they have not chosen one. */
	private static String locale(AccountIdentity account) {
		return com.anadepot.core.shared.Languages.of(account.preferredLocale());
	}

	/** Display only: control characters removed, whitespace collapsed, capped; empty = none. */
	static String cleanName(String raw) {
		if (raw == null) {
			return null;
		}
		var c = raw.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip();
		if (c.isEmpty()) {
			return null;
		}
		return c.length() > MAX_NAME ? c.substring(0, MAX_NAME).strip() : c;
	}
}
