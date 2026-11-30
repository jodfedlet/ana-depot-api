package com.anadepot.core.staff;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.staff.model.Permission;
import com.anadepot.core.staff.model.StaffRole;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The owner-approved D14 table, restated here on purpose: changing a role's rights must be a deliberate edit of THIS test too. */
class StaffRoleTest {

	@Test
	void ownerHasEverything() {
		assertThat(StaffRole.OWNER.permissions()).containsExactlyInAnyOrder(Permission.values());
	}

	@Test
	void administratorRunsOperationsAndTheTeamButCannotLockASignIn() {
		Set<Permission> expected = EnumSet.allOf(Permission.class);
		expected.remove(Permission.SECURITY_MANAGE);
		assertThat(StaffRole.ADMIN.permissions()).isEqualTo(expected);
		assertThat(StaffRole.ADMIN.allows(Permission.SETTINGS_MANAGE)).isTrue();
		assertThat(StaffRole.ADMIN.allows(Permission.TEAM_MANAGE)).isTrue();
		assertThat(StaffRole.ADMIN.allows(Permission.REPORTS_VIEW)).isTrue();
	}

	@Test
	void managerHasOperationsButNotTheTeamTheStoreOrAccountSecurity() {
		Set<Permission> expected = EnumSet.allOf(Permission.class);
		expected.remove(Permission.SETTINGS_MANAGE);
		expected.remove(Permission.TEAM_MANAGE);
		expected.remove(Permission.SECURITY_MANAGE);
		assertThat(StaffRole.MANAGER.permissions()).isEqualTo(expected);
		assertThat(StaffRole.MANAGER.allows(Permission.REPORTS_VIEW)).isTrue();
		assertThat(StaffRole.MANAGER.allows(Permission.CATALOG_MANAGE)).isTrue();
	}

	@Test
	void counterStaffWorkReservationsAndCashAndReadStockCustomersAndMessages() {
		assertThat(StaffRole.STAFF.permissions()).containsExactlyInAnyOrder(Permission.RESERVATIONS, Permission.PAYMENTS_RECORD, Permission.INVENTORY_VIEW, Permission.CUSTOMERS_VIEW, Permission.NOTIFICATIONS_VIEW);
		assertThat(StaffRole.STAFF.allows(Permission.PAYMENTS_CORRECT)).isFalse();
		assertThat(StaffRole.STAFF.allows(Permission.CATALOG_MANAGE)).isFalse();
		assertThat(StaffRole.STAFF.allows(Permission.REPORTS_VIEW)).isFalse();
		assertThat(StaffRole.STAFF.allows(Permission.INVENTORY_ADJUST)).isFalse();
		assertThat(StaffRole.STAFF.allows(Permission.CUSTOMERS_EDIT)).isFalse();
		assertThat(StaffRole.STAFF.allows(Permission.TEAM_MANAGE)).isFalse();
		assertThat(StaffRole.STAFF.allows(Permission.SETTINGS_MANAGE)).isFalse();
		assertThat(StaffRole.STAFF.allows(Permission.SECURITY_MANAGE)).isFalse();
	}
}
