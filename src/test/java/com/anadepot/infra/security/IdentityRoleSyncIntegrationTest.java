package com.anadepot.infra.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.core.customer.model.AccountStatus;
import com.anadepot.core.customer.repository.AccountSettingsRepository;
import com.anadepot.core.staff.model.StaffRole;
import com.anadepot.infra.ApiTestSupport;
import com.anadepot.infra.persistence.AuditEventJpaRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Administrator roles managed in the sign-in provider's dashboard ({@code app_metadata.roles}) and synchronized into the staff table: by the provider's webhook and by reconciliation of
 * every verified token. The real security chain, real controllers and PostgreSQL; tokens are signed with a LOCAL key, so this proves OUR enforcement and NOT the provider's issuing of
 * {@code app_metadata} or the delivery of its webhooks (docs/auth.md says what must be verified on the hosted project).
 */
@TestPropertySource(properties = { "ana.identity-sync.webhook-secret=" + IdentityRoleSyncIntegrationTest.SECRET })
class IdentityRoleSyncIntegrationTest extends ApiTestSupport {

	static final String SECRET = "unit-test-webhook-secret-0123456789-abcdef";
	private static final String OWNER_ONLY = "/api/v1/admin/staff";
	private static final String MANAGER_AND_UP = "/api/v1/admin/categories";
	private static final String ANY_STAFF = "/api/v1/admin/reservations";

	@Autowired AuditEventJpaRepository audits;
	@Autowired AccountSettingsRepository accounts;

	// ---- helpers --------------------------------------------------------------------------------------------

	private static Map<String, Object> rolesIn(String metadataKey, Object roles) {
		return Map.of(metadataKey, Map.of("provider", "email", "roles", roles));
	}

	/** A token as the provider issues it AFTER the role was assigned: signed, current, carrying the trusted list. */
	private static String adminToken(UUID id, String... roles) {
		return tokenIssuedAt(id, Instant.now().minusSeconds(5), Instant.now().plusSeconds(600), rolesIn("app_metadata", List.of(roles)));
	}

	private static String plainToken(UUID id, Instant issuedAt) {
		return tokenIssuedAt(id, issuedAt, Instant.now().plusSeconds(600), Map.of());
	}

	private static Map<String, Object> userEvent(String type, UUID id, List<String> roles, Instant updatedAt, String bannedUntil) {
		var record = new HashMap<String, Object>();
		record.put("id", id.toString());
		record.put("email", id + "@example.test");
		record.put("raw_app_meta_data", Map.of("provider", "email", "roles", roles));
		record.put("updated_at", updatedAt.toString());
		record.put("banned_until", bannedUntil);
		record.put("deleted_at", null);
		var body = new HashMap<String, Object>();
		body.put("type", type);
		body.put("schema", "auth");
		body.put("table", "users");
		body.put("record", "DELETE".equals(type) ? null : record);
		body.put("old_record", "DELETE".equals(type) ? record : null);
		return body;
	}

	private ResultActions webhook(Object body, String secret) throws Exception {
		var request = MockMvcRequestBuilders.post("/api/v1/webhooks/supabase/auth").contentType("application/json").content(json(body));
		if (secret != null) {
			request.header("X-Webhook-Secret", secret);
		}
		return mvc.perform(request);
	}

	private List<String> audited(UUID id) {
		return audits.findByTargetTypeAndTargetIdOrderByOccurredAtAsc("staff_member", id.toString()).stream().map(a -> a.getAction()).toList();
	}

	// ---- assignment and first sign-in (reconciliation of a verified token) ------------------------------------

	@Test
	void aVerifiedTokenCarryingTheTrustedAdminRoleMakesAFirstTimeUserAnOwnerWithTheApplicationContext() throws Exception {
		var id = UUID.randomUUID();
		var token = adminToken(id, "admin");

		get(OWNER_ONLY, token).andExpect(status().isOk());
		get("/api/v1/admin/settings/pickup", token).andExpect(status().isOk());
		get("/api/v1/me", token).andExpect(status().isOk())
				.andExpect(jsonPath("$.userId").value(id.toString()))
				.andExpect(jsonPath("$.staff").value(true)).andExpect(jsonPath("$.role").value("OWNER")).andExpect(jsonPath("$.roles[0]").value("OWNER"))
				.andExpect(jsonPath("$.accountStatus").value("ACTIVE"))
				.andExpect(jsonPath("$.capabilities", hasItem("ADMINISTRATION"))).andExpect(jsonPath("$.permissions", hasItem("TEAM_MANAGE")));
		assertThat(staffDirectory.isActiveIdentityManaged(id)).isTrue();
		assertThat(audited(id)).containsExactly("STAFF_GRANTED_BY_IDENTITY");
		assertThat(accounts.find(id)).as("the application account exists after the first synchronization").isPresent();
	}

	@Test
	void repeatedRequestsWithTheSameTokenChangeNothingAndAuditOnce() throws Exception {
		var id = UUID.randomUUID();
		var token = adminToken(id, "admin");
		for (int i = 0; i < 4; i++) {
			get(ANY_STAFF, token).andExpect(status().isOk());
		}
		assertThat(audited(id)).containsExactly("STAFF_GRANTED_BY_IDENTITY");
	}

	@Test
	void managerAndStaffNamesGrantExactlyThoseRolesAndOwnerOnlyEndpointsStayClosed() throws Exception {
		var manager = adminToken(UUID.randomUUID(), "manager");
		get(MANAGER_AND_UP, manager).andExpect(status().isOk());
		get(OWNER_ONLY, manager).andExpect(status().isForbidden());

		var counter = adminToken(UUID.randomUUID(), "staff");
		get(ANY_STAFF, counter).andExpect(status().isOk());
		get(MANAGER_AND_UP, counter).andExpect(status().isForbidden());

		var both = UUID.randomUUID();
		get("/api/v1/me", adminToken(both, "staff", "Manager", "ADMIN", "unknown")).andExpect(jsonPath("$.role").value("OWNER"));   // case-insensitive, the strongest wins, unknown names are ignored
	}

	@Test
	void onlyTheTrustedMetadataListGrantsAnything() throws Exception {
		var id = UUID.randomUUID();
		var future = Instant.now().plusSeconds(600);
		var past = Instant.now().minusSeconds(5);
		var forged = new String[] {
				tokenIssuedAt(id, past, future, rolesIn("user_metadata", List.of("admin"))),                       // the person can edit user_metadata
				tokenIssuedAt(id, past, future, Map.of("app_metadata", Map.of("role", "admin", "is_admin", true))),   // not the convention key
				tokenIssuedAt(id, past, future, Map.of("roles", List.of("admin"))),                                // top-level claim
				tokenIssuedAt(id, past, future, rolesIn("app_metadata", List.of("superuser", "root"))),            // unknown names
				tokenIssuedAt(id, past, future, rolesIn("app_metadata", "nobody")),
				tokenIssuedAt(id, past, future, rolesIn("app_metadata", Map.of("admin", true))),
				tokenIssuedAt(id, past, future, Map.of("app_metadata", "admin")) };
		for (var token : forged) {
			get(OWNER_ONLY, token).andExpect(status().isForbidden());
			get(ANY_STAFF, token).andExpect(status().isForbidden());
			get("/api/v1/me", token).andExpect(status().isOk()).andExpect(jsonPath("$.staff").value(false)).andExpect(jsonPath("$.capabilities", not(hasItem("ADMINISTRATION"))));
		}
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
	}

	@Test
	void anInvalidExpiredOrForgedTokenNeverReachesTheSynchronization() throws Exception {
		var id = UUID.randomUUID();
		var claims = rolesIn("app_metadata", List.of("admin"));
		var expired = tokenIssuedAt(id, Instant.now().minus(Duration.ofHours(2)), Instant.now().minus(Duration.ofHours(1)), claims);
		var forgedSignature = tokenIssuedAt(id, Instant.now().minusSeconds(5), Instant.now().plusSeconds(600), claims, untrustedKey());
		get(OWNER_ONLY, expired).andExpect(status().isUnauthorized());
		get(OWNER_ONLY, forgedSignature).andExpect(status().isUnauthorized());
		get(OWNER_ONLY, "not-a-token").andExpect(status().isUnauthorized());
		get(OWNER_ONLY, null).andExpect(status().isUnauthorized());
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
		assertThat(audited(id)).isEmpty();
	}

	// ---- removal and stale tokens -----------------------------------------------------------------------------

	@Test
	void aMissedWebhookIsCaughtByTheNextTokenThatNoLongerCarriesTheRole() throws Exception {
		var id = UUID.randomUUID();
		get(OWNER_ONLY, adminToken(id, "admin")).andExpect(status().isOk());

		// the role was removed at the provider, the webhook never arrived, and the person's token was refreshed: the new token has no role
		var refreshed = plainToken(id, Instant.now().plusSeconds(1));
		get(OWNER_ONLY, refreshed).andExpect(status().isForbidden());
		get("/api/v1/me", refreshed).andExpect(jsonPath("$.staff").value(false)).andExpect(jsonPath("$.roles").isEmpty());
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
		assertThat(audited(id)).containsExactly("STAFF_GRANTED_BY_IDENTITY", "STAFF_REVOKED_BY_IDENTITY");
	}

	@Test
	void aWebhookRemovalDeniesAtOnceEvenToATokenThatStillCarriesTheRoleAndNoStaleTokenRestoresIt() throws Exception {
		var id = UUID.randomUUID();
		var oldToken = adminToken(id, "admin");
		get(OWNER_ONLY, oldToken).andExpect(status().isOk());

		var removedAt = Instant.now().plusSeconds(2);
		webhook(userEvent("UPDATE", id, List.of(), removedAt, null), SECRET).andExpect(status().isOk()).andExpect(jsonPath("$.result").value("REVOKED"));

		get(OWNER_ONLY, oldToken).andExpect(status().isForbidden());   // the token (valid for up to an hour) still says admin; the staff table no longer does
		get(ANY_STAFF, oldToken).andExpect(status().isForbidden());
		get("/api/v1/me", oldToken).andExpect(jsonPath("$.staff").value(false));
		for (int i = 0; i < 3; i++) {
			get(OWNER_ONLY, oldToken).andExpect(status().isForbidden());   // repeated use of the stale token never brings the access back
		}
		assertThat(audited(id)).containsExactly("STAFF_GRANTED_BY_IDENTITY", "STAFF_REVOKED_BY_IDENTITY");
	}

	@Test
	void aRoleThatIsAssignedAgainAfterARemovalWorksWithAFreshTokenOnly() throws Exception {
		var id = UUID.randomUUID();
		get(OWNER_ONLY, adminToken(id, "admin")).andExpect(status().isOk());
		var removedAt = Instant.now().plusSeconds(2);
		webhook(userEvent("UPDATE", id, List.of(), removedAt, null), SECRET).andExpect(status().isOk());

		var regrantedAt = removedAt.plusSeconds(5);
		webhook(userEvent("UPDATE", id, List.of("admin"), regrantedAt, null), SECRET).andExpect(jsonPath("$.result").value("GRANTED"));
		get(OWNER_ONLY, tokenIssuedAt(id, regrantedAt.plusSeconds(1), regrantedAt.plusSeconds(600), rolesIn("app_metadata", List.of("admin")))).andExpect(status().isOk());
	}

	@Test
	void changingTheRoleAtTheProviderChangesThePermissions() throws Exception {
		var id = UUID.randomUUID();
		get(OWNER_ONLY, adminToken(id, "admin")).andExpect(status().isOk());
		var at = Instant.now().plusSeconds(2);
		webhook(userEvent("UPDATE", id, List.of("staff"), at, null), SECRET).andExpect(jsonPath("$.result").value("ROLE_CHANGED"));
		var fresh = tokenIssuedAt(id, at.plusSeconds(1), at.plusSeconds(600), rolesIn("app_metadata", List.of("staff")));
		get(OWNER_ONLY, fresh).andExpect(status().isForbidden());
		get(ANY_STAFF, fresh).andExpect(status().isOk());
		get("/api/v1/me", fresh).andExpect(jsonPath("$.role").value("STAFF"));
		assertThat(audited(id)).contains("STAFF_ROLE_CHANGED_BY_IDENTITY");
	}

	// ---- webhook: authentication, replay, ordering, malformed input -------------------------------------------

	@Test
	void theWebhookGrantsARoleBeforeThePersonEverSignsInAndAnOlderTokenCannotUndoIt() throws Exception {
		var id = UUID.randomUUID();
		var earlierToken = plainToken(id, Instant.now().minusSeconds(30));   // signed in before the role existed
		var at = Instant.now();
		webhook(userEvent("UPDATE", id, List.of("admin"), at, null), SECRET).andExpect(status().isOk()).andExpect(jsonPath("$.result").value("GRANTED"));

		get(OWNER_ONLY, earlierToken).andExpect(status().isOk());   // OUR table says staff; the older token's missing role is stale, not a revocation
		assertThat(staffDirectory.isActiveIdentityManaged(id)).isTrue();
	}

	@Test
	void theEventTimeSentByTheTriggerBeatsAStaleUpdatedAtSoATokenIssuedBeforeTheGrantCannotUndoIt() throws Exception {
		var id = UUID.randomUUID();
		var tokenBeforeTheGrant = plainToken(id, Instant.now().minusSeconds(60));   // refreshed a minute ago: it cannot contain a role assigned just now
		var grant = userEvent("UPDATE", id, List.of("admin"), Instant.now().minus(Duration.ofHours(3)), null);   // raw SQL edits do not bump updated_at: hours old
		grant.put("event_at", Instant.now().toString());
		webhook(grant, SECRET).andExpect(jsonPath("$.result").value("GRANTED"));

		get(OWNER_ONLY, tokenBeforeTheGrant).andExpect(status().isOk());   // its missing role is older than the grant: not evidence of a removal
		get(OWNER_ONLY, tokenBeforeTheGrant).andExpect(status().isOk());
		get(OWNER_ONLY, plainToken(id, Instant.now().plusSeconds(5))).andExpect(status().isForbidden());   // a token issued AFTER the grant that lacks the role: the role was removed since
	}

	@Test
	void duplicateAndOutOfOrderDeliveriesConverge() throws Exception {
		var id = UUID.randomUUID();
		var grantedAt = Instant.now();
		var grant = userEvent("UPDATE", id, List.of("admin"), grantedAt, null);
		webhook(grant, SECRET).andExpect(jsonPath("$.result").value("GRANTED"));
		webhook(grant, SECRET).andExpect(jsonPath("$.result").value("UNCHANGED"));   // an exact redelivery
		webhook(grant, SECRET).andExpect(jsonPath("$.result").value("UNCHANGED"));
		assertThat(audited(id)).containsExactly("STAFF_GRANTED_BY_IDENTITY");

		var removedAt = grantedAt.plusSeconds(10);
		webhook(userEvent("UPDATE", id, List.of(), removedAt, null), SECRET).andExpect(jsonPath("$.result").value("REVOKED"));
		// the grant arrives AGAIN, late: it is older than the removal that was already applied
		webhook(grant, SECRET).andExpect(jsonPath("$.result").value("STALE"));
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
	}

	@Test
	void theWebhookRefusesCallsWithoutTheSharedSecret() throws Exception {
		var id = UUID.randomUUID();
		var body = userEvent("UPDATE", id, List.of("admin"), Instant.now(), null);
		webhook(body, null).andExpect(status().isUnauthorized());
		webhook(body, "").andExpect(status().isUnauthorized());
		webhook(body, "wrong-secret").andExpect(status().isUnauthorized());
		webhook(body, SECRET.substring(0, SECRET.length() - 1)).andExpect(status().isUnauthorized());
		webhook(body, SECRET + "x").andExpect(status().isUnauthorized());
		// a bearer token of a customer, or even of an administrator, is NOT the webhook's credential
		mvc.perform(MockMvcRequestBuilders.post("/api/v1/webhooks/supabase/auth").contentType("application/json").content(json(body)).header("Authorization", "Bearer " + newStaffToken()))
				.andExpect(status().isUnauthorized());
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
		assertThat(audited(id)).isEmpty();
	}

	@Test
	void malformedOrPartialPayloadsChangeNothing() throws Exception {
		var id = UUID.randomUUID();
		get(OWNER_ONLY, adminToken(id, "admin")).andExpect(status().isOk());

		webhook("this is not json", SECRET).andExpect(status().isBadRequest());
		var noMetadata = userEvent("UPDATE", id, List.of(), Instant.now().plusSeconds(3), null);
		((Map<?, ?>) noMetadata.get("record")).remove("raw_app_meta_data");
		webhook(noMetadata, SECRET).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("app_metadata_missing"));   // a partial record is never read as "no roles"
		var badId = userEvent("UPDATE", id, List.of(), Instant.now().plusSeconds(3), null);
		((Map<String, Object>) badId.get("record")).put("id", "not-a-uuid");
		webhook(badId, SECRET).andExpect(status().isBadRequest());
		var otherTable = userEvent("UPDATE", id, List.of(), Instant.now().plusSeconds(3), null);
		otherTable.put("table", "identities");
		webhook(otherTable, SECRET).andExpect(status().isOk()).andExpect(jsonPath("$.result").value("IGNORED"));
		var otherType = userEvent("TRUNCATE", id, List.of(), Instant.now().plusSeconds(3), null);
		webhook(otherType, SECRET).andExpect(jsonPath("$.result").value("IGNORED"));

		assertThat(staffDirectory.isActiveIdentityManaged(id)).as("none of the above removed the administrator").isTrue();
	}

	// ---- disabled and deleted users ---------------------------------------------------------------------------

	@Test
	void aDisabledUserLosesAdministrationAtOnceAndAReEnabledOneGetsItBack() throws Exception {
		var id = UUID.randomUUID();
		var token = adminToken(id, "admin");
		get(OWNER_ONLY, token).andExpect(status().isOk());

		var bannedAt = Instant.now().plusSeconds(2);
		webhook(userEvent("UPDATE", id, List.of("admin"), bannedAt, Instant.now().plus(Duration.ofDays(30)).toString()), SECRET).andExpect(jsonPath("$.result").value("REVOKED"));
		get(OWNER_ONLY, token).andExpect(status().isForbidden());
		get("/api/v1/me", token).andExpect(status().isOk()).andExpect(jsonPath("$.accountStatus").value("SUSPENDED")).andExpect(jsonPath("$.staff").value(false)).andExpect(jsonPath("$.capabilities").isEmpty());
		put("/api/v1/me/preferences", Map.of("currency", "USD"), token).andExpect(status().isForbidden());   // a suspended account is refused everywhere but /me
		assertThat(accounts.status(id)).isEqualTo(AccountStatus.SUSPENDED);

		// still-valid tokens cannot lift the suspension: they know nothing about bans
		get(OWNER_ONLY, tokenIssuedAt(id, bannedAt.plusSeconds(1), bannedAt.plusSeconds(600), rolesIn("app_metadata", List.of("admin")))).andExpect(status().isForbidden());
		assertThat(accounts.status(id)).isEqualTo(AccountStatus.SUSPENDED);

		var unbannedAt = bannedAt.plusSeconds(60);
		webhook(userEvent("UPDATE", id, List.of("admin"), unbannedAt, null), SECRET).andExpect(jsonPath("$.result").value("GRANTED"));
		assertThat(accounts.status(id)).isEqualTo(AccountStatus.ACTIVE);
		get(OWNER_ONLY, tokenIssuedAt(id, unbannedAt.plusSeconds(1), unbannedAt.plusSeconds(600), rolesIn("app_metadata", List.of("admin")))).andExpect(status().isOk());
	}

	@Test
	void aDeletedUserLosesAdministrationEvenWhenTheStaffRowWasCreatedInThisApplication() throws Exception {
		var local = UUID.randomUUID();
		staffDirectory.grant(local, null, "created in the Team page");
		get(OWNER_ONLY, token(local)).andExpect(status().isOk());

		webhook(userEvent("DELETE", local, List.of(), Instant.now(), null), SECRET).andExpect(status().isOk()).andExpect(jsonPath("$.result").value("REVOKED"));
		get(OWNER_ONLY, token(local)).andExpect(status().isForbidden());
		assertThat(staffDirectory.isActiveStaff(local)).isFalse();
		assertThat(accounts.status(local)).isEqualTo(AccountStatus.SUSPENDED);
		webhook(userEvent("DELETE", local, List.of(), Instant.now(), null), SECRET).andExpect(jsonPath("$.result").value("UNCHANGED"));   // replay of the deletion
	}

	@Test
	void aSuspensionDecidedByATeamMemberIsNotLiftedByAnEnableEvent() throws Exception {
		var customer = UUID.randomUUID();
		accounts.save(com.anadepot.core.customer.model.AccountSettings.defaults(customer).withStatus(AccountStatus.SUSPENDED, UUID.randomUUID(), Instant.now()));
		webhook(userEvent("UPDATE", customer, List.of(), Instant.now(), null), SECRET).andExpect(status().isOk());
		assertThat(accounts.status(customer)).isEqualTo(AccountStatus.SUSPENDED);
	}

	// ---- members managed in this application ------------------------------------------------------------------

	@Test
	void aMemberCreatedInThisApplicationIsNeverChangedByTheRoleSynchronization() throws Exception {
		var local = UUID.randomUUID();
		staffDirectory.grant(local, null, "created in the Team page", StaffRole.MANAGER);

		get(MANAGER_AND_UP, plainToken(local, Instant.now().plusSeconds(1))).andExpect(status().isOk());   // a token without any role does not remove them
		get(OWNER_ONLY, adminToken(local, "admin")).andExpect(status().isForbidden());                         // a role at the provider does not promote them
		webhook(userEvent("UPDATE", local, List.of(), Instant.now().plusSeconds(3), null), SECRET).andExpect(jsonPath("$.result").value("UNCHANGED"));
		webhook(userEvent("UPDATE", local, List.of("admin"), Instant.now().plusSeconds(6), null), SECRET).andExpect(jsonPath("$.result").value("UNCHANGED"));
		get(MANAGER_AND_UP, plainToken(local, Instant.now().plusSeconds(10))).andExpect(status().isOk());
		assertThat(staffDirectory.isActiveIdentityManaged(local)).isFalse();
	}

	@Test
	void theTeamPageCannotChangeAnIdentityManagedMemberBecauseTheNextSynchronizationWouldUndoIt() throws Exception {
		var id = UUID.randomUUID();
		get(OWNER_ONLY, adminToken(id, "admin")).andExpect(status().isOk());
		var owner = newStaffToken();

		put("/api/v1/admin/staff/" + id, Map.of("active", false), owner).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("managed_by_identity_provider"));
		put("/api/v1/admin/staff/" + id + "/role", Map.of("role", "STAFF"), owner).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("managed_by_identity_provider"));
		get(OWNER_ONLY, adminToken(id, "admin")).andExpect(status().isOk());
		get(OWNER_ONLY, owner).andExpect(jsonPath("$[?(@.userId == '" + id + "')].identityManaged").exists());
	}

	// ---- who may do what --------------------------------------------------------------------------------------

	@Test
	void customersAndAnonymousCallersCannotAssignOrChangeAdministratorRoles() throws Exception {
		var customer = UUID.randomUUID();
		var customerToken = token(customer);
		var target = UUID.randomUUID();
		var other = newStaffToken();

		put("/api/v1/admin/staff/" + target + "/role", Map.of("role", "OWNER"), customerToken).andExpect(status().isForbidden());
		put("/api/v1/admin/staff/" + customer, Map.of("active", true), customerToken).andExpect(status().isForbidden());
		put("/api/v1/admin/staff/" + customer + "/role", Map.of("role", "OWNER"), null).andExpect(status().isUnauthorized());
		post("/api/v1/admin/staff/invitations", Map.of("note", "me", "role", "OWNER"), customerToken, null).andExpect(status().isForbidden());
		get(OWNER_ONLY, customerToken).andExpect(status().isForbidden());
		get(ANY_STAFF, customerToken).andExpect(status().isForbidden());
		// the manager role cannot manage the team either
		put("/api/v1/admin/staff/" + customer + "/role", Map.of("role", "OWNER"), adminToken(UUID.randomUUID(), "manager")).andExpect(status().isForbidden());
		assertThat(staffDirectory.isActiveStaff(customer)).isFalse();
		assertThat(other).isNotBlank();
	}

	@Test
	void preferencesAndProfileSurviveARoleAssignment() throws Exception {
		var id = UUID.randomUUID();
		var plain = plainToken(id, Instant.now().minusSeconds(5));
		put("/api/v1/me/preferences", Map.of("currency", "USD", "locale", "ht"), plain).andExpect(status().isOk());

		var at = Instant.now().plusSeconds(1);
		webhook(userEvent("INSERT", id, List.of("admin"), at, null), SECRET).andExpect(jsonPath("$.result").value("GRANTED"));

		var fresh = tokenIssuedAt(id, at.plusSeconds(1), at.plusSeconds(600), Map.of("app_metadata", Map.of("roles", List.of("admin")), "user_metadata", Map.of("full_name", "Marie Joseph")));
		get("/api/v1/me", fresh).andExpect(status().isOk())
				.andExpect(jsonPath("$.preferences.currency").value("USD")).andExpect(jsonPath("$.preferences.locale").value("ht"))
				.andExpect(jsonPath("$.profile.displayName").value("Marie Joseph")).andExpect(jsonPath("$.accountStatus").value("ACTIVE"))
				.andExpect(jsonPath("$.staff").value(true)).andExpect(jsonPath("$.role").value("OWNER"));
		var settings = accounts.find(id).orElseThrow();
		assertThat(settings.preferredCurrency().name()).isEqualTo("USD");
		assertThat(settings.preferredLocale()).isEqualTo("ht");
	}

	@Test
	void adminNavigationDataIsReturnedToAnAdministratorAndWithheldFromACustomer() throws Exception {
		var admin = adminToken(UUID.randomUUID(), "admin");
		get("/api/v1/me", admin).andExpect(jsonPath("$.permissions", hasItem("CATALOG_MANAGE"))).andExpect(jsonPath("$.capabilities", hasItem("ADMINISTRATION")));
		get("/api/v1/me", token(UUID.randomUUID())).andExpect(jsonPath("$.permissions").isEmpty()).andExpect(jsonPath("$.capabilities", not(hasItem("ADMINISTRATION"))));
	}
}
