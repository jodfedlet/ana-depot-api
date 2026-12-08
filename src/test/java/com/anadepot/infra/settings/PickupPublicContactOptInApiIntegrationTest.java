package com.anadepot.infra.settings;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.infra.ApiTestSupport;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * F2 opt-in over HTTP: once the owner has approved the store's phone and e-mail as public business information ({@code ANA_PICKUP_PUBLIC_CONTACT=true}),
 * the public pickup answer carries them. The default (not approved) is covered by {@link PickupSettingsApiIntegrationTest}; a disabled pickup still publishes nothing.
 */
@TestPropertySource(properties = "ana.pickup.public-contact=true")
class PickupPublicContactOptInApiIntegrationTest extends ApiTestSupport {

	@Autowired StoreSettingJpaRepository settingsJpa;

	@BeforeEach
	void neverConfigured() {
		settingsJpa.deleteAll();
	}

	private static Map<String, Object> settings(boolean enabled, Long version) {
		var m = new java.util.HashMap<String, Object>(Map.of("enabled", enabled, "unavailableMessage", Map.of("fr", "Fermé (test)", "ht", ""),
				"location", Map.of("storeName", "Opt-in Store", "addressLine", "2 Opt-in Street", "city", "Test City", "region", "Test Region", "country", "HT",
						"phone", "+509 1111 2222", "email", "public@example.test", "schedule", List.of(Map.of("day", 1, "open", true, "from", "08:00", "to", "16:00")),
						"additionalLocationInfo", Map.of("fr", "", "ht", ""), "closureInfo", Map.of()),
				"instructions", Map.of("general", Map.of("fr", "Référence", "ht", "Referans")), "holdPeriodDays", 3));
		if (version != null) {
			m.put("version", version);
		}
		return m;
	}

	@Test
	void approvedContactIsPublishedWhileAvailableButNeverWhenDisabled() throws Exception {
		var admin = newStaffToken();
		put("/api/v1/admin/settings/pickup", settings(true, null), admin).andExpect(status().isOk());
		get("/api/v1/store/pickup", null).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("available"))
				.andExpect(jsonPath("$.location.phone").value("+509 1111 2222"))
				.andExpect(jsonPath("$.location.email").value("public@example.test"));
		put("/api/v1/admin/settings/pickup", settings(false, 0L), admin).andExpect(status().isOk());
		get("/api/v1/store/pickup", null).andExpect(jsonPath("$.status").value("disabled"))
				.andExpect(jsonPath("$.location").doesNotExist())
				.andExpect(jsonPath("$.instructions").doesNotExist());
	}
}
