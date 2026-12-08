package com.anadepot.infra.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.core.io.ClassPathResource;

/** D6, owner decision 2026-12-08: the global hold-period default is THREE days, in code and in the shipped configuration; an explicit value still wins. */
class ReservationHoldDefaultTest {

	@Test
	void theBoundDefaultIsThreeDaysAndAnExplicitValueIsKept() {
		var unset = new Binder(new MapConfigurationPropertySource(Map.of())).bindOrCreate("ana.reservation", ReservationPolicyProperties.class);
		assertThat(unset.defaultHoldDays()).isEqualTo(3);
		var explicit = new Binder(new MapConfigurationPropertySource(Map.of("ana.reservation.default-hold-days", "6"))).bindOrCreate("ana.reservation", ReservationPolicyProperties.class);
		assertThat(explicit.defaultHoldDays()).isEqualTo(6);
	}

	@Test
	void theShippedConfigurationDefaultsTheEnvironmentVariableToThreeDays() throws IOException {
		var yaml = new String(new ClassPathResource("application.yaml").getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
		assertThat(yaml).contains("default-hold-days: ${ANA_RESERVATION_HOLD_DAYS:3}");
	}
}
