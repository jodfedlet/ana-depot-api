package com.anadepot.core.settings.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.shared.LocalizedText;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StoreDefaultsTest {

	@Test
	void aStoreThatWasNeverSavedReceivesDefaultsWithoutAnInventedAddress() {
		var applied = StoreDefaults.apply(PickupSettings.notConfigured(), 3);
		assertThat(applied.enabled()).isTrue();
		assertThat(applied.version()).isNull();
		// D6 (owner decision 2026-12-08): an unset hold period stays unset; the approved default (3 days) is applied by the hold policy, not stored
		assertThat(applied.holdPeriodDays()).isNull();
		assertThat(applied.instructions().policy().in("fr")).contains("conservée 3 jours");
		assertThat(applied.instructions().policy().in("ht")).contains("pandan 3 jou");
		assertThat(applied.instructions().ready().in("fr")).contains("conservée 3 jours");
		assertThat(applied.location().storeName()).isEqualTo("Ana Dépôt");
		assertThat(applied.location().addressLine()).isEmpty();
		assertThat(applied.location().phone()).isEmpty();
		assertThat(applied.location().email()).isNull();
		assertThat(StoreDefaults.openingHoursAreDefault(applied)).isTrue();
		assertThat(applied.instructions().general().in("fr")).contains("référence");
		assertThat(applied.instructions().general().in("ht")).isNotBlank();
		assertThat(applied.availability()).isEqualTo(PickupSettings.Availability.NOT_CONFIGURED);
	}

	@Test
	void savedValuesAreKeptIncludingAnExplicitHoldAndCustomHours() {
		var customHours = List.of(new DaySchedule(1, true, "10:00", "14:00"));
		var location = new PickupLocation("Magasin Kreyòl", "12 Rue Test", "Okap", "Nord", "HT", null, "+509 1111 2222", "shop@example.test",
				LocalizedText.empty(), customHours, LocalizedText.of("fr", "Fermé le 1er janvier"));
		var instructions = new PickupInstructions(LocalizedText.of("fr", "Texte du magasin"), null, null, null, null);
		var saved = new PickupSettings(false, LocalizedText.of("ht", "Fèmen"), location, instructions, 9, 4L, Instant.parse("2026-01-01T00:00:00Z"),
				UUID.fromString("00000000-0000-0000-0000-000000000001"));

		var applied = StoreDefaults.apply(saved, 3);

		assertThat(applied.enabled()).isFalse();
		assertThat(applied.version()).isEqualTo(4L);
		assertThat(applied.holdPeriodDays()).isEqualTo(9);
		assertThat(applied.instructions().policy().in("fr")).contains("conservée 9 jours");   // the default text names the store's own number
		assertThat(applied.location().storeName()).isEqualTo("Magasin Kreyòl");
		assertThat(applied.location().addressLine()).isEqualTo("12 Rue Test");
		assertThat(applied.location().schedule()).isEqualTo(customHours);
		assertThat(StoreDefaults.openingHoursAreDefault(applied)).isFalse();
		assertThat(applied.instructions().general().in("fr")).isEqualTo("Texte du magasin");
		assertThat(applied.instructions().contact().in("fr")).contains("contactez");
		assertThat(applied.location().closureInfo().in("fr")).isEqualTo("Fermé le 1er janvier");
		assertThat(applied.unavailableMessage().in("ht")).isEqualTo("Fèmen");
	}

	@Test
	void oneDayIsSingularInFrenchAndANonPositiveDefaultIsRefused() {
		assertThat(StoreDefaults.apply(PickupSettings.notConfigured(), 1).instructions().policy().in("fr")).contains("conservée 1 jour.");
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> StoreDefaults.apply(PickupSettings.notConfigured(), 0)).isInstanceOf(IllegalArgumentException.class);
	}
}
