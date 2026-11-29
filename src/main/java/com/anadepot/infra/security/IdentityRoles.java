package com.anadepot.infra.security;

import com.anadepot.core.staff.model.StaffRole;
import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * THE role convention of the sign-in provider's trusted metadata: {@code app_metadata.roles}, a list of names. {@code app_metadata} can only be written with the project's
 * service credentials or from the dashboard; {@code user_metadata} (which the person can edit) is never read.
 *
 * <pre>
 *   admin   -> OWNER    (alias: owner)
 *   manager -> MANAGER
 *   staff   -> STAFF
 * </pre>
 * Unknown names are ignored; with several known names the most powerful role wins. Matching is case-insensitive.
 */
final class IdentityRoles {

	static final String CLAIM = "app_metadata";
	static final String KEY = "roles";

	private IdentityRoles() {
	}

	/** The role the trusted {@code app_metadata} object grants, or empty. Anything that is not an object with a list (or one string) under {@code roles} grants nothing. */
	static Optional<StaffRole> fromAppMetadata(Object appMetadata) {
		if (!(appMetadata instanceof Map<?, ?> map)) {
			return Optional.empty();
		}
		var roles = map.get(KEY);
		if (roles instanceof String single) {
			return named(single);
		}
		if (roles instanceof Collection<?> list) {
			StaffRole best = null;
			for (var item : list) {
				if (item instanceof String name) {
					var role = named(name).orElse(null);
					if (role != null && (best == null || role.ordinal() < best.ordinal())) {
						best = role;   // OWNER is declared first: the lowest ordinal is the most powerful
					}
				}
			}
			return Optional.ofNullable(best);
		}
		return Optional.empty();
	}

	static Optional<StaffRole> named(String name) {
		if (name == null) {
			return Optional.empty();
		}
		return switch (name.strip().toLowerCase(Locale.ROOT)) {
			case "admin", "owner" -> Optional.of(StaffRole.OWNER);
			case "manager" -> Optional.of(StaffRole.MANAGER);
			case "staff" -> Optional.of(StaffRole.STAFF);
			default -> Optional.empty();
		};
	}
}
