package com.anadepot.core.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.core.delivery.model.CoverageArea;
import com.anadepot.core.delivery.model.DeliveryAddress;
import com.anadepot.core.delivery.model.HaitiPlace;
import com.anadepot.core.delivery.model.DeliveryQuote;
import com.anadepot.core.delivery.model.DeliveryZone;
import com.anadepot.core.delivery.model.HaitiDepartment;
import com.anadepot.core.delivery.model.ZoneRate;
import com.anadepot.core.delivery.model.ZoneStatus;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Which zone covers an address and what it costs: the pure rules (made-up places and amounts). */
class DeliveryQuoteTest {

	private static final Money ORDER = Money.of("1000.00", SupportedCurrency.HTG);

	private static DeliveryZone zone(String name, ZoneStatus status, String fee, String minimum, CoverageArea... areas) {
		var rate = new ZoneRate(Money.of(fee, SupportedCurrency.HTG), minimum == null ? null : Money.of(minimum, SupportedCurrency.HTG));
		return new DeliveryZone(UUID.randomUUID(), name, status, List.of(areas), List.of(rate), null, null, Set.of(), null, null, null, null, null);
	}

	private static CoverageArea area(String commune, String locality) {
		return new CoverageArea(HaitiDepartment.OUEST, commune, locality);
	}

	private static DeliveryAddress at(String commune, String locality) {
		return DeliveryAddress.inHaiti(new HaitiPlace(HaitiDepartment.OUEST, null, "Ouest", null, commune, null, null), locality, "Rue 1", null, null, null);
	}

	@Test
	void theMostSpecificZoneWins_andSpellingDoesNotMatter() {
		var zones = List.of(zone("Department", ZoneStatus.ACTIVE, "900", null, area(null, null)), zone("Commune", ZoneStatus.ACTIVE, "500", null, area("Pétion-Ville", null)),
				zone("Quarter", ZoneStatus.ACTIVE, "250", null, area("Petion Ville", "Quartier Test")));
		assertThat(DeliveryQuote.resolve(true, zones, at("petion ville", "QUARTIER  TEST"), ORDER).zone().name()).isEqualTo("Quarter");
		assertThat(DeliveryQuote.resolve(true, zones, at("PÉTION-VILLE", "elsewhere"), ORDER).zone().name()).isEqualTo("Commune");
		assertThat(DeliveryQuote.resolve(true, zones, at("Another", null), ORDER).zone().name()).isEqualTo("Department");
		assertThat(DeliveryQuote.resolve(true, zones, DeliveryAddress.inHaiti(new HaitiPlace(HaitiDepartment.NORD, null, "Nord", null, "Petion Ville", null, null), null, null, null, null, null), ORDER).status()).isEqualTo(DeliveryQuote.Status.OUTSIDE_AREA);
	}

	@Test
	void everyWayDeliveryCanBeUnavailableIsNamed() {
		var active = zone("A", ZoneStatus.ACTIVE, "500", "2000", area("Alpha", null));
		var paused = zone("P", ZoneStatus.PAUSED, "500", null, area("Beta", null));
		var inactive = zone("I", ZoneStatus.INACTIVE, "500", null, area("Gamma", null));
		var zones = List.of(active, paused, inactive);
		assertThat(DeliveryQuote.resolve(false, zones, at("Alpha", null), ORDER).status()).isEqualTo(DeliveryQuote.Status.DISABLED);
		assertThat(DeliveryQuote.resolve(true, zones, at("Alpha", null), ORDER).status()).isEqualTo(DeliveryQuote.Status.BELOW_MINIMUM);
		assertThat(DeliveryQuote.resolve(true, zones, at("Beta", null), ORDER).status()).isEqualTo(DeliveryQuote.Status.ZONE_PAUSED);
		assertThat(DeliveryQuote.resolve(true, zones, at("Gamma", null), ORDER).status()).isEqualTo(DeliveryQuote.Status.OUTSIDE_AREA);
		assertThat(DeliveryQuote.resolve(true, zones, at("Alpha", null), Money.of("5000.00", SupportedCurrency.USD)).status()).isEqualTo(DeliveryQuote.Status.CURRENCY_NOT_SERVED);
		assertThat(DeliveryQuote.resolve(true, zones, at("Alpha", null), Money.of("2000.00", SupportedCurrency.HTG)).available()).isTrue();
	}

	@Test
	void aZoneNeedsCoverageAndAFee_andListsAPlaceOnce() {
		assertThatThrownBy(() -> zone("Z", ZoneStatus.ACTIVE, "1", null)).isInstanceOf(DomainRuleViolation.class).hasFieldOrPropertyWithValue("code", "zone_coverage_required");
		assertThatThrownBy(() -> zone("Z", ZoneStatus.ACTIVE, "1", null, area("Pétion-Ville", null), area("petion ville", null)))
				.hasFieldOrPropertyWithValue("code", "zone_area_duplicate");
		assertThatThrownBy(() -> area(null, "Quartier")).hasFieldOrPropertyWithValue("code", "area_invalid");
	}
}
