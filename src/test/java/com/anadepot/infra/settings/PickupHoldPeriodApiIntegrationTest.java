package com.anadepot.infra.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.infra.ApiTestSupport;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

/**
 * D6, owner decision 2026-12-08: the approved hold period is THREE days. A store that set no number of its own keeps "none" (null) in its settings, the
 * admin read reports the effective 3 days separately, and saving the settings as read never turns the default into a stored number. Regression for the
 * 7ddd6d3 behaviour, where every read filled the setting with 5 and the first save persisted it.
 */
class PickupHoldPeriodApiIntegrationTest extends ApiTestSupport {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired StoreSettingJpaRepository settingsJpa;

	@BeforeEach
	void neverConfigured() {
		settingsJpa.deleteAll();
	}

	private static Map<String, Object> settings(Integer holdPeriodDays) {
		var m = new HashMap<String, Object>(Map.of("enabled", true, "unavailableMessage", Map.of("fr", "", "ht", ""),
				"location", Map.of("storeName", "Hold Store", "addressLine", "3 Hold Street", "city", "Test City", "region", "Test Region", "country", "HT",
						"phone", "+509 2222 3333", "email", "hold@example.test", "schedule", List.of(Map.of("day", 1, "open", true, "from", "08:00", "to", "16:00")),
						"additionalLocationInfo", Map.of("fr", "", "ht", ""), "closureInfo", Map.of()),
				"instructions", Map.of("general", Map.of("fr", "Référence", "ht", "Referans"))));
		m.put("holdPeriodDays", holdPeriodDays);   // null allowed: "the store sets none"
		return m;
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> adminRead(String token) throws Exception {
		return JSON.readValue(get("/api/v1/admin/settings/pickup", token).andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), Map.class);
	}

	private String storedValue() {
		return settingsJpa.findAll().stream().filter(e -> "pickup".equals(e.settingKey)).findFirst().orElseThrow().value;
	}

	@Test
	void unsetResolvesToTheApprovedThreeDaysWithoutBecomingAStoredNumber() throws Exception {
		var admin = newStaffToken();
		var read = adminRead(admin);
		assertThat(read.get("holdPeriodDays")).isNull();
		assertThat(read.get("effectiveHoldPeriodDays")).isEqualTo(3);

		// the default customer texts name the number of days that applies
		get("/api/v1/store/pickup", null).andExpect(status().isOk())
				.andExpect(jsonPath("$.instructions.policy.fr").value(org.hamcrest.Matchers.containsString("conservée 3 jours")))
				.andExpect(jsonPath("$.instructions.policy.ht").value(org.hamcrest.Matchers.containsString("pandan 3 jou")))
				.andExpect(jsonPath("$.instructions.ready.fr").value(org.hamcrest.Matchers.containsString("conservée 3 jours")));
	}

	@Test
	void savingTheSettingsAsReadKeepsTheDefaultUnsetInsteadOfPersistingAFallback() throws Exception {
		var admin = newStaffToken();
		put("/api/v1/admin/settings/pickup", settings(null), admin).andExpect(status().isOk())
				.andExpect(jsonPath("$.holdPeriodDays").doesNotExist())
				.andExpect(jsonPath("$.effectiveHoldPeriodDays").value(3));

		// read-modify-write, exactly what the admin form and API clients do: send back what was read, change something else
		var read = adminRead(admin);
		read.remove("effectiveHoldPeriodDays");
		@SuppressWarnings("unchecked")
		var location = new HashMap<String, Object>((Map<String, Object>) read.get("location"));
		location.put("city", "Other City");
		read.put("location", location);
		put("/api/v1/admin/settings/pickup", read, admin).andExpect(status().isOk());

		var after = adminRead(admin);
		assertThat(after.get("holdPeriodDays")).isNull();
		assertThat(after.get("effectiveHoldPeriodDays")).isEqualTo(3);
		var stored = JSON.readTree(storedValue());
		assertThat(stored.get("holdPeriodDays") == null || stored.get("holdPeriodDays").isNull()).as("stored hold period: %s", stored.get("holdPeriodDays")).isTrue();
		assertThat(storedValue()).doesNotContain("\"holdPeriodDays\":5").doesNotContain("\"holdPeriodDays\":3");
	}

	@Test
	void anExplicitStoreNumberIsKeptAppliedAndWordedAndCanBeClearedBackToTheDefault() throws Exception {
		var admin = newStaffToken();
		put("/api/v1/admin/settings/pickup", settings(7), admin).andExpect(status().isOk())
				.andExpect(jsonPath("$.holdPeriodDays").value(7))
				.andExpect(jsonPath("$.effectiveHoldPeriodDays").value(7));
		assertThat(JSON.readTree(storedValue()).get("holdPeriodDays").asInt()).isEqualTo(7);
		get("/api/v1/store/pickup", null)
				.andExpect(jsonPath("$.instructions.policy.fr").value(org.hamcrest.Matchers.containsString("conservée 7 jours")))
				.andExpect(jsonPath("$.holdPeriodDays").doesNotExist());   // internal setting, not public

		// an explicit 5 stays an explicit 5 (only the unset case changed)
		var five = settings(5);
		five.put("version", 0);
		put("/api/v1/admin/settings/pickup", five, admin).andExpect(status().isOk())
				.andExpect(jsonPath("$.holdPeriodDays").value(5))
				.andExpect(jsonPath("$.effectiveHoldPeriodDays").value(5));

		var cleared = settings(null);
		cleared.put("version", 1);
		put("/api/v1/admin/settings/pickup", cleared, admin).andExpect(status().isOk())
				.andExpect(jsonPath("$.holdPeriodDays").doesNotExist())
				.andExpect(jsonPath("$.effectiveHoldPeriodDays").value(3));
	}
}
