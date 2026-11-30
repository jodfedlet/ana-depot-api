package com.anadepot.core.staff.model;

import java.util.EnumSet;
import java.util.Set;

/**
 * The four fixed roles. There are no custom roles: this table is the whole model.
 * OWNER has every permission. ADMIN runs the store and the team but cannot lock a customer's sign-in ({@link Permission#SECURITY_MANAGE});
 * the service also refuses an administrator who tries to change or remove the owner. MANAGER runs operations and cannot change the team or the store.
 * STAFF works the counter: reservations, cash, and reading stock, customers and messages.
 */
public enum StaffRole {
	OWNER(EnumSet.allOf(Permission.class)),
	ADMIN(adminPermissions()),
	MANAGER(EnumSet.of(Permission.RESERVATIONS, Permission.PAYMENTS_RECORD, Permission.PAYMENTS_CORRECT, Permission.PAYMENTS_VERIFY, Permission.INVENTORY_VIEW, Permission.INVENTORY_ADJUST,
			Permission.CATALOG_MANAGE, Permission.CUSTOMERS_VIEW, Permission.CUSTOMERS_EDIT, Permission.REPORTS_VIEW, Permission.NOTIFICATIONS_VIEW, Permission.NOTIFICATIONS_RESEND)),
	STAFF(EnumSet.of(Permission.RESERVATIONS, Permission.PAYMENTS_RECORD, Permission.INVENTORY_VIEW, Permission.CUSTOMERS_VIEW, Permission.NOTIFICATIONS_VIEW));

	private final Set<Permission> permissions;

	StaffRole(Set<Permission> permissions) {
		this.permissions = Set.copyOf(permissions);
	}

	public Set<Permission> permissions() {
		return permissions;
	}

	public boolean allows(Permission permission) {
		return permissions.contains(permission);
	}

	/** Everything the owner has except locking a customer's sign-in. */
	private static Set<Permission> adminPermissions() {
		var set = EnumSet.allOf(Permission.class);
		set.remove(Permission.SECURITY_MANAGE);
		return set;
	}
}
