package com.anadepot.infra.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.core.staff.model.StaffRole;
import com.anadepot.infra.reservation.ReservationHttpSupport;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * The checkout must never be blocked by missing OPTIONAL legal content, and consent must never be bypassed when terms exist: the server decides, from what the owner published.
 */
class OrderTermsApiIntegrationTest extends ReservationHttpSupport {

	@Autowired com.anadepot.core.settings.service.OrderTermsService terms;

	String owner;

	@BeforeEach
	void setUp() {
		ensurePickupAvailable();
		owner = newStaffToken();
		terms.unpublish(terms.current().storedVersion(), staff);
	}

	@AfterEach
	void restore() {
		terms.unpublish(terms.current().storedVersion(), staff);
	}

	Map<String, Object> publishBody(String version, String url, Long stored) {
		var m = new LinkedHashMap<String, Object>();
		m.put("version", version);
		m.put("url", url);
		m.put("storedVersion", stored);
		return m;
	}

	Map<String, Object> order(boolean acknowledged, boolean sendField) throws Exception {
		var product = stockedMattress(50);
		var request = request(freshPhone(), line(product, 1, "HTG"));
		if (sendField) {
			request.put("acknowledgedTerms", acknowledged);
		} else {
			request.remove("acknowledgedTerms");
		}
		return request;
	}

	@Test
	void withoutPublishedTermsAnOrderIsPlacedWithoutAnyAcknowledgement_andNothingIsRecorded() throws Exception {
		var policies = body(get("/api/v1/store/policies", null).andExpect(status().isOk()).andReturn());
		assertThat(policies.get("termsRequired").asBoolean()).isFalse();
		assertThat(policies.get("termsVersion").isNull()).isTrue();
		for (var request : new Map[] { order(false, false), order(false, true) }) {
			@SuppressWarnings("unchecked") var view = body(post("/api/v1/reservations", (Map<String, Object>) request, null, key()).andExpect(status().isCreated()).andReturn());
			var stored = reservations.get(UUID.fromString(view.get("id").asString()));
			assertThat(stored.termsVersion()).isNull();
			assertThat(stored.termsAcceptedAt()).isNull();   // nothing was accepted, so nothing is claimed
		}
	}

	@Test
	void theOwnerPublishesTerms_andFromThenOnTheServerRefusesAnOrderThatDoesNotAcceptThem() throws Exception {
		put("/api/v1/admin/settings/terms", publishBody("2026-12-v1", "/info/terms", null), owner).andExpect(status().isOk()).andExpect(jsonPath("$.version").value("2026-12-v1"))
				.andExpect(jsonPath("$.source").value("STORE")).andExpect(jsonPath("$.published").value(true));
		var policies = body(get("/api/v1/store/policies", null).andExpect(status().isOk()).andReturn());
		assertThat(policies.get("termsRequired").asBoolean()).isTrue();
		assertThat(policies.get("termsVersion").asString()).isEqualTo("2026-12-v1");
		assertThat(policies.get("termsUrl").asString()).isEqualTo("/info/terms");
		post("/api/v1/reservations", order(false, false), null, key()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].code").value("terms_not_acknowledged"));
		post("/api/v1/reservations", order(false, true), null, key()).andExpect(status().isUnprocessableContent());
		var view = body(post("/api/v1/reservations", order(true, true), null, key()).andExpect(status().isCreated()).andReturn());
		var stored = reservations.get(UUID.fromString(view.get("id").asString()));
		assertThat(stored.termsVersion()).isEqualTo("2026-12-v1");
		assertThat(stored.termsAcceptedAt()).isNotNull();
	}

	@Test
	void unpublishingUnblocksOrdersAgain() throws Exception {
		var published = body(put("/api/v1/admin/settings/terms", publishBody("v-temp", null, null), owner).andExpect(status().isOk()).andReturn());
		post("/api/v1/reservations", order(false, true), null, key()).andExpect(status().isUnprocessableContent());
		send(MockMvcRequestBuilders.delete("/api/v1/admin/settings/terms?storedVersion=" + published.get("storedVersion").asLong()), owner).andExpect(status().isOk())
				.andExpect(jsonPath("$.published").value(false));
		post("/api/v1/reservations", order(false, true), null, key()).andExpect(status().isCreated());
	}

	@Test
	void theLabelAndTheLinkAreValidated() throws Exception {
		for (var bad : new String[] { "", "   ", "-x", "a".repeat(41), "<script>" }) {
			put("/api/v1/admin/settings/terms", publishBody(bad, null, null), owner).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].field").value("version"));
		}
		for (var badUrl : new String[] { "http://insecure.example", "//evil.example/x", "javascript:alert(1)", "ftp://x", "/ has space" }) {
			put("/api/v1/admin/settings/terms", publishBody("v1", badUrl, null), owner).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].field").value("url"));
		}
		put("/api/v1/admin/settings/terms", publishBody("v1", "https://shop.example/terms", null), owner).andExpect(status().isOk());
		assertThat(terms.current().published()).isTrue();
	}

	@Test
	void onlyTheOwnerPublishes_andAConcurrentEditIsDetected() throws Exception {
		var manager = newStaffToken(StaffRole.MANAGER);
		put("/api/v1/admin/settings/terms", publishBody("v1", null, null), manager).andExpect(status().isForbidden());
		put("/api/v1/admin/settings/terms", publishBody("v1", null, null), null).andExpect(status().isUnauthorized());
		get("/api/v1/admin/settings/terms", newStaffToken(StaffRole.STAFF)).andExpect(status().isForbidden());
		put("/api/v1/admin/settings/terms", publishBody("v1", null, null), owner).andExpect(status().isOk());
		put("/api/v1/admin/settings/terms", publishBody("v2", null, null), owner).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("concurrent_update"));
	}
}
