package com.anadepot.infra.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.infra.ApiTestSupport;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Role synchronization has no switch: with NO optional property set at all, the trusted {@code app_metadata.roles} of a verified token is applied. Everything else a person or a
 * browser can say about roles is ignored. (Detailed grant / change / removal / ban scenarios: {@link IdentityRoleSyncIntegrationTest}.) Tokens are signed with a local key: this proves our
 * enforcement, not Supabase's issuing of {@code app_metadata}.
 */
class IdentityRoleSyncDefaultIntegrationTest extends ApiTestSupport {

	private static String token(UUID id, Instant issuedAt, Map<String, Object> claims) {
		return tokenIssuedAt(id, issuedAt, Instant.now().plusSeconds(600), claims);
	}

	@Test
	void theTrustedRoleListGrantsAdministrationWithoutAnyFeatureFlag() throws Exception {
		var id = UUID.randomUUID();
		var t = token(id, Instant.now().minusSeconds(5), Map.of("app_metadata", Map.of("roles", List.of("admin"))));
		get("/api/v1/admin/staff", t).andExpect(status().isOk());
		get("/api/v1/me", t).andExpect(status().isOk()).andExpect(jsonPath("$.staff").value(true)).andExpect(jsonPath("$.role").value("OWNER"));
		assertThat(staffDirectory.isActiveStaff(id)).isTrue();
	}

	@Test
	void aRoleRemovedAtTheProviderIsWithdrawnAtTheNextTokenAndAnOlderTokenCannotBringItBack() throws Exception {
		var id = UUID.randomUUID();
		var granted = token(id, Instant.now().minusSeconds(30), Map.of("app_metadata", Map.of("roles", List.of("admin"))));
		get("/api/v1/admin/reservations", granted).andExpect(status().isOk());
		var revoked = token(id, Instant.now().minusSeconds(5), Map.of("app_metadata", Map.of("provider", "email")));
		get("/api/v1/admin/reservations", revoked).andExpect(status().isForbidden());
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
		get("/api/v1/admin/reservations", granted).andExpect(status().isForbidden());   // the stale token still says "admin"
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
	}

	@Test
	void anUnknownRoleNameGrantsNothing() throws Exception {
		var id = UUID.randomUUID();
		var t = token(id, Instant.now().minusSeconds(5), Map.of("app_metadata", Map.of("roles", List.of("superuser", "root", "ADMINISTRATOR"))));
		get("/api/v1/admin/reservations", t).andExpect(status().isForbidden());
		get("/api/v1/me", t).andExpect(status().isOk()).andExpect(jsonPath("$.staff").value(false));
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
	}

	@Test
	void rolesInUserMetadataOrAnywhereButTrustedAppMetadataAreIgnored() throws Exception {
		var id = UUID.randomUUID();
		var t = token(id, Instant.now().minusSeconds(5),
				Map.of("user_metadata", Map.of("roles", List.of("admin"), "role", "admin"), "roles", List.of("admin"), "role", "admin", "is_admin", true));
		get("/api/v1/admin/reservations", t).andExpect(status().isForbidden());
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
	}

	@Test
	void rolesSuppliedByTheFrontendInHeadersParametersOrBodiesAreIgnored() throws Exception {
		var id = UUID.randomUUID();
		var t = token(id, Instant.now().minusSeconds(5), Map.of());
		mvc.perform(MockMvcRequestBuilders.get("/api/v1/admin/reservations").queryParam("roles", "admin").queryParam("role", "admin").header("X-Roles", "admin").header("X-User-Role", "admin")
				.header("Authorization", "Bearer " + t)).andExpect(status().isForbidden());
		put("/api/v1/me/preferences", Map.of("locale", "fr", "roles", List.of("admin"), "role", "OWNER", "staff", true), t).andExpect(status().isOk());
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
		get("/api/v1/admin/reservations", t).andExpect(status().isForbidden());
	}

	@Test
	void theWebhookEndpointDoesNotExistWithoutASecret() throws Exception {
		var body = Map.of("type", "UPDATE", "schema", "auth", "table", "users", "record", Map.of("id", UUID.randomUUID().toString(), "raw_app_meta_data", Map.of("roles", List.of("admin"))));
		mvc.perform(MockMvcRequestBuilders.post("/api/v1/webhooks/supabase/auth").contentType("application/json").content(json(body)).header("X-Webhook-Secret", "a".repeat(40)))
				.andExpect(status().isNotFound());
	}
}
