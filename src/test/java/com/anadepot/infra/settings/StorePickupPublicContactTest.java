package com.anadepot.infra.settings;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** F2 (owner instruction 2026-12-08): the store's phone and e-mail are public business information only once the owner approves them. */
class StorePickupPublicContactTest {

	private final PickupDtos.LocationDto saved = new PickupDtos.LocationDto("Store", "1 Street", "City", "Region", "HT", null, "+509 0000 0000", "store@example.test",
			Map.of("fr", "", "ht", ""), List.of(new PickupDtos.ScheduleDto(1, true, "09:00", "17:00")), Map.of("fr", "", "ht", ""));

	@Test
	void notApprovedTheContactIsLeftOutButTheAddressAndHoursStay() {
		var shown = StorePickupController.publicLocation(saved, false);
		assertThat(shown.phone()).isNull();
		assertThat(shown.email()).isNull();
		assertThat(shown.addressLine()).isEqualTo("1 Street");
		assertThat(shown.schedule()).hasSize(1);
	}

	@Test
	void approvedTheContactIsPublished() {
		var shown = StorePickupController.publicLocation(saved, true);
		assertThat(shown.phone()).isEqualTo("+509 0000 0000");
		assertThat(shown.email()).isEqualTo("store@example.test");
	}

	@Test
	void notApprovedThePublicJsonHasNoContactKeysAtAll() {
		var json = JsonMapper.builder().build().writeValueAsString(StorePickupController.publicLocation(saved, false));
		assertThat(json).doesNotContain("\"phone\"").doesNotContain("\"email\"").contains("\"addressLine\":\"1 Street\"");
	}

	@Test
	void theDefaultWhenNothingIsConfiguredIsNotApproved() {
		var bound = new Binder(new MapConfigurationPropertySource(Map.of())).bindOrCreate("ana.pickup", PickupPublicProperties.class);
		assertThat(bound.publicContact()).isFalse();
		var approved = new Binder(new MapConfigurationPropertySource(Map.of("ana.pickup.public-contact", "true"))).bindOrCreate("ana.pickup", PickupPublicProperties.class);
		assertThat(approved.publicContact()).isTrue();
	}
}
