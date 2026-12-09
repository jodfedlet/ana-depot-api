package com.anadepot.infra.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.infra.reservation.ReservationHttpSupport;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * GET /api/v1/me is the application context: identity from the token, everything else ours (profile, preferences, status, capabilities). Preferences are stored by the API;
 * a suspended account is refused everywhere except /me, which says so; the browser can neither grant itself anything nor reactivate itself.
 */
class ApplicationContextApiIntegrationTest extends ReservationHttpSupport {

	@BeforeEach
	void pickup() {
		ensurePickupAvailable();
	}

	private static Map<String, Object> profile() {
		var m = new LinkedHashMap<String, Object>();
		m.put("firstName", "Marie");
		m.put("lastName", "Joseph");
		m.put("dialCode", "+509");
		m.put("phone", "3711" + (int) (Math.random() * 9000 + 1000));
		m.put("email", "marie@example.test");
		return m;
	}

	@Test
	void aNewAccountGetsAnActiveContextWithNoPreferencesAndTheCustomerCapabilitiesOnly() throws Exception {
		get("/api/v1/me", token(UUID.randomUUID())).andExpect(status().isOk()).andExpect(jsonPath("$.accountStatus").value("ACTIVE"))
				.andExpect(jsonPath("$.preferences.currency").doesNotExist()).andExpect(jsonPath("$.preferences.locale").doesNotExist())
				.andExpect(jsonPath("$.profile.complete").value(false)).andExpect(jsonPath("$.staff").value(false))
				.andExpect(jsonPath("$.capabilities", org.hamcrest.Matchers.containsInAnyOrder("RESERVE", "OWN_RESERVATIONS", "EDIT_PROFILE", "EDIT_PREFERENCES")));
	}

	@Test
	void theContextNeedsAValidTokenAndNeverTrustsClientSuppliedRoles() throws Exception {
		get("/api/v1/me", null).andExpect(status().isUnauthorized());
		// claims a user can set themselves (metadata, role) grant nothing
		var forged = token(UUID.randomUUID(), Map.of("role", "service_role", "app_metadata", Map.of("role", "admin", "staff", true), "user_metadata", Map.of("role", "OWNER", "staff", true)));
		get("/api/v1/me", forged).andExpect(jsonPath("$.staff").value(false)).andExpect(jsonPath("$.permissions").isEmpty()).andExpect(jsonPath("$.role").doesNotExist())
				.andExpect(jsonPath("$.capabilities", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("ADMINISTRATION"))));
	}

	@Test
	void staffGetTheAdministrationCapabilityFromTheStaffTableOnly() throws Exception {
		get("/api/v1/me", newStaffToken()).andExpect(jsonPath("$.staff").value(true)).andExpect(jsonPath("$.capabilities", org.hamcrest.Matchers.hasItem("ADMINISTRATION")));
	}

	@Test
	void theProfileNameComesFromTheCustomerRecordAndTheProviderNameIsOnlyAFallback() throws Exception {
		var user = UUID.randomUUID();
		var meta = Map.<String, Object>of("full_name", "  Jean\u0007  Provider ", "avatar_url", "https://lh3.googleusercontent.com/a/pic=s96-c");
		get("/api/v1/me", token(user, Map.of("user_metadata", meta))).andExpect(jsonPath("$.profile.displayName").value("Jean Provider"))
				.andExpect(jsonPath("$.profile.avatarUrl").value("https://lh3.googleusercontent.com/a/pic=s96-c")).andExpect(jsonPath("$.profile.complete").value(false));
		put("/api/v1/me/profile", profile(), token(user)).andExpect(status().isOk());
		get("/api/v1/me", token(user, Map.of("user_metadata", meta))).andExpect(jsonPath("$.profile.displayName").value("Marie Joseph")).andExpect(jsonPath("$.profile.firstName").value("Marie"))
				.andExpect(jsonPath("$.profile.complete").value(true));
	}

	@Test
	void onlyHttpsPicturesOnAllowedHostsAreReturned() throws Exception {
		for (var url : List.of("http://lh3.googleusercontent.com/a.png", "https://evil.example/a.png", "javascript:alert(1)", "https://user:pw@lh3.googleusercontent.com/a.png", "https://lh3.googleusercontent.com:8443/a.png", "not a url")) {
			get("/api/v1/me", token(UUID.randomUUID(), Map.of("user_metadata", Map.of("avatar_url", url)))).andExpect(jsonPath("$.profile.avatarUrl").doesNotExist());
		}
	}

	@Test
	void preferencesArePersistedByTheApiAndReturnedByTheContext() throws Exception {
		var user = UUID.randomUUID();
		var token = token(user);
		put("/api/v1/me/preferences", Map.of("currency", "USD", "locale", "ht"), token).andExpect(status().isOk()).andExpect(jsonPath("$.currency").value("USD")).andExpect(jsonPath("$.locale").value("ht"));
		// another token of the same user (another device) sees them: they live in the database, not in the browser
		get("/api/v1/me", token(user)).andExpect(jsonPath("$.preferences.currency").value("USD")).andExpect(jsonPath("$.preferences.locale").value("ht"));
		put("/api/v1/me/preferences", Map.of("currency", "HTG"), token).andExpect(status().isOk());
		get("/api/v1/me", token).andExpect(jsonPath("$.preferences.currency").value("HTG")).andExpect(jsonPath("$.preferences.locale").doesNotExist());
		// someone else is untouched
		get("/api/v1/me", token(UUID.randomUUID())).andExpect(jsonPath("$.preferences.currency").doesNotExist());
	}

	@Test
	void preferencesAreValidatedAndNeedASignedInUser() throws Exception {
		put("/api/v1/me/preferences", Map.of("currency", "USD"), null).andExpect(status().isUnauthorized());
		var token = token(UUID.randomUUID());
		put("/api/v1/me/preferences", Map.of("currency", "EUR", "locale", "de"), token).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors.length()").value(2));
		// English is a supported language: stored (V31 widens the column's check) and read back
		put("/api/v1/me/preferences", Map.of("locale", "en"), token).andExpect(status().isOk());
		get("/api/v1/me", token).andExpect(jsonPath("$.preferences.locale").value("en"));
		// a body cannot carry a status: the field is ignored and the account stays active
		put("/api/v1/me/preferences", Map.of("currency", "USD", "status", "SUSPENDED", "accountStatus", "SUSPENDED"), token).andExpect(status().isOk());
		get("/api/v1/me", token).andExpect(jsonPath("$.accountStatus").value("ACTIVE"));
	}

	@Test
	void ownerSuspendsAndReactivatesACustomerAccountAndTheApiEnforcesItEverywhere() throws Exception {
		var user = UUID.randomUUID();
		var token = token(user);
		var customerId = body(put("/api/v1/me/profile", profile(), token).andExpect(status().isOk()).andReturn()).get("id").asString();
		var owner = newStaffToken();

		put("/api/v1/admin/customers/" + customerId + "/account-status", Map.of("status", "SUSPENDED"), owner).andExpect(status().isOk()).andExpect(jsonPath("$.accountStatus").value("SUSPENDED"));
		get("/api/v1/admin/customers/" + customerId, owner).andExpect(jsonPath("$.accountStatus").value("SUSPENDED"));

		// the same still-valid token: the context says suspended and offers nothing; everything account-related is refused
		get("/api/v1/me", token).andExpect(status().isOk()).andExpect(jsonPath("$.accountStatus").value("SUSPENDED")).andExpect(jsonPath("$.capabilities").isEmpty())
				.andExpect(jsonPath("$.staff").value(false));
		get("/api/v1/me/profile", token).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("account_suspended"));
		get("/api/v1/me/reservations", token).andExpect(status().isForbidden());
		put("/api/v1/me/preferences", Map.of("currency", "HTG"), token).andExpect(status().isForbidden());
		// a person cannot lift their own suspension
		put("/api/v1/admin/customers/" + customerId + "/account-status", Map.of("status", "ACTIVE"), token).andExpect(status().isForbidden());

		put("/api/v1/admin/customers/" + customerId + "/account-status", Map.of("status", "ACTIVE"), owner).andExpect(status().isOk()).andExpect(jsonPath("$.accountStatus").value("ACTIVE"));
		get("/api/v1/me/profile", token).andExpect(status().isOk());
		get("/api/v1/me", token).andExpect(jsonPath("$.capabilities", org.hamcrest.Matchers.hasItem("RESERVE")));
	}

	@Test
	void aSuspendedAccountCannotReserveWithItsTokenButGuestsAreUnaffected() throws Exception {
		var mattress = stockedMattress(20);
		var user = UUID.randomUUID();
		var token = token(user);
		var customerId = body(put("/api/v1/me/profile", profile(), token).andExpect(status().isOk()).andReturn()).get("id").asString();
		put("/api/v1/admin/customers/" + customerId + "/account-status", Map.of("status", "SUSPENDED"), newStaffToken()).andExpect(status().isOk());

		var phone = freshPhone();
		post("/api/v1/reservations", request(phone, line(mattress, 1, "HTG")), token, "key-" + UUID.randomUUID()).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("account_suspended"));
		var guest = reserve(request(phone, line(mattress, 1, "HTG")), null);
		assertThat(guest).isNotNull();
	}

	@Test
	void suspensionIsRefusedForGuestRecordsAndForActiveTeamMembersAndIsOwnerOnly() throws Exception {
		var owner = newStaffToken();
		var mattress = stockedMattress(5);
		var guestPhone = freshPhone();
		reserve(request(guestPhone, line(mattress, 1, "HTG")), null);
		var guestCustomerId = body(get("/api/v1/admin/customers?kind=GUEST&q=" + guestPhone, owner).andExpect(status().isOk()).andReturn()).get("items").get(0).get("id").asString();
		put("/api/v1/admin/customers/" + guestCustomerId + "/account-status", Map.of("status", "SUSPENDED"), owner).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("customer_has_no_account"));
		// a team member who is also a registered customer cannot be locked out through the customer screen
		var member = UUID.randomUUID();
		staffDirectory.grant(member, null, "test");
		var memberCustomer = body(put("/api/v1/me/profile", profile(), token(member)).andExpect(status().isOk()).andReturn()).get("id").asString();
		put("/api/v1/admin/customers/" + memberCustomer + "/account-status", Map.of("status", "SUSPENDED"), owner).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("account_is_staff"));
		// a manager (not owner) is refused
		put("/api/v1/admin/customers/" + memberCustomer + "/account-status", Map.of("status", "SUSPENDED"), newStaffToken(com.anadepot.core.staff.model.StaffRole.MANAGER)).andExpect(status().isForbidden());
	}
}
