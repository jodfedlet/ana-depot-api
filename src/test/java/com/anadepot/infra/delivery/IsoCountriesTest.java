package com.anadepot.infra.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.delivery.model.IsoCountries;
import java.util.Locale;
import org.junit.jupiter.api.Test;

class IsoCountriesTest {

	@Test
	void theListIsExactlyTheIsoTableOfTheJdk() {
		assertThat(IsoCountries.ALL).hasSize(249).isEqualTo(Locale.getISOCountries(Locale.IsoCountryCode.PART1_ALPHA2));
		assertThat(IsoCountries.isAssigned("HT")).isTrue();
		assertThat(IsoCountries.isAssigned("ht")).isFalse();
		assertThat(IsoCountries.isAssigned(null)).isFalse();
	}
}
