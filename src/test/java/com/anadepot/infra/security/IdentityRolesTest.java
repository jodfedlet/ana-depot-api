package com.anadepot.infra.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.staff.model.StaffRole;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The role convention ({@code app_metadata.roles}) and the webhook's secret comparison: pure functions, no database. */
class IdentityRolesTest {

	private static Map<String, Object> roles(Object value) {
		return Map.of("roles", value);
	}

	@Test
	void adminAndOwnerNamesGrantTheOwnerRoleManagerAndStaffGrantTheirOwn() {
		assertThat(IdentityRoles.fromAppMetadata(roles(List.of("admin")))).contains(StaffRole.OWNER);
		assertThat(IdentityRoles.fromAppMetadata(roles(List.of("owner")))).contains(StaffRole.OWNER);
		assertThat(IdentityRoles.fromAppMetadata(roles(List.of("manager")))).contains(StaffRole.MANAGER);
		assertThat(IdentityRoles.fromAppMetadata(roles(List.of("staff")))).contains(StaffRole.STAFF);
		assertThat(IdentityRoles.fromAppMetadata(roles("admin"))).as("a single string is accepted").contains(StaffRole.OWNER);
	}

	@Test
	void matchingIsCaseInsensitiveIgnoresSpacesAndUnknownNamesAndTheStrongestRoleWins() {
		assertThat(IdentityRoles.fromAppMetadata(roles(List.of("  ADMIN  ")))).contains(StaffRole.OWNER);
		assertThat(IdentityRoles.fromAppMetadata(roles(List.of("staff", "Manager", "billing")))).contains(StaffRole.MANAGER);
		assertThat(IdentityRoles.fromAppMetadata(roles(List.of("staff", "admin", "manager")))).contains(StaffRole.OWNER);
		assertThat(IdentityRoles.fromAppMetadata(roles(List.of("billing", "superuser", "root")))).isEmpty();
	}

	@Test
	void everythingThatIsNotTheConventionGrantsNothing() {
		assertThat(IdentityRoles.fromAppMetadata(null)).isEmpty();
		assertThat(IdentityRoles.fromAppMetadata("admin")).isEmpty();
		assertThat(IdentityRoles.fromAppMetadata(List.of("admin"))).isEmpty();
		assertThat(IdentityRoles.fromAppMetadata(Map.of())).isEmpty();
		assertThat(IdentityRoles.fromAppMetadata(Map.of("role", "admin"))).as("the singular key is not the convention").isEmpty();
		assertThat(IdentityRoles.fromAppMetadata(Map.of("is_admin", true, "admin", true))).isEmpty();
		assertThat(IdentityRoles.fromAppMetadata(roles(Map.of("admin", true)))).isEmpty();
		assertThat(IdentityRoles.fromAppMetadata(roles(Arrays.asList(1, true, null, List.of("admin"))))).as("only strings count").isEmpty();
		assertThat(IdentityRoles.fromAppMetadata(roles(""))).isEmpty();
	}

	@Test
	void theWebhookSecretIsComparedExactly() {
		var secret = "0123456789abcdef0123456789abcdef";
		assertThat(IdentityWebhookController.sameSecret(secret, secret)).isTrue();
		assertThat(IdentityWebhookController.sameSecret(null, secret)).isFalse();
		assertThat(IdentityWebhookController.sameSecret("", secret)).isFalse();
		assertThat(IdentityWebhookController.sameSecret(secret + " ", secret)).isFalse();
		assertThat(IdentityWebhookController.sameSecret(secret.toUpperCase(), secret)).isFalse();
		assertThat(IdentityWebhookController.sameSecret(secret.substring(1), secret)).isFalse();
	}

	@Test
	void theWebhookExistsOnlyWithALongEnoughSecret() {
		var longSecret = "x".repeat(IdentitySyncProperties.MIN_SECRET_LENGTH);
		assertThat(new IdentitySyncProperties(longSecret).webhookConfigured()).isTrue();
		assertThat(new IdentitySyncProperties("").webhookConfigured()).isFalse();
		assertThat(new IdentitySyncProperties("short").webhookConfigured()).isFalse();
		assertThat(new IdentitySyncProperties(null).webhookConfigured()).isFalse();
		assertThat(new IdentitySyncProperties(" ".repeat(40)).webhookConfigured()).as("blank is not a secret").isFalse();
		assertThat(new IdentitySyncProperties(longSecret).toString()).doesNotContain(longSecret);
	}
}
