package com.anadepot.core.settings;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.settings.model.NotificationDefaults;
import org.junit.jupiter.api.Test;

/** E-mail is the customer channel when nothing has been saved. A saved value is left alone. */
class NotificationDefaultsTest {

	@Test
	void emailIsTheChannelWhenNothingIsConfigured() {
		assertThat(NotificationDefaults.channel(null)).isEqualTo(NotificationDefaults.EMAIL);
		assertThat(NotificationDefaults.channel("")).isEqualTo(NotificationDefaults.EMAIL);
		assertThat(NotificationDefaults.channel("   ")).isEqualTo(NotificationDefaults.EMAIL);
		assertThat(NotificationDefaults.customized(null)).isFalse();
		assertThat(NotificationDefaults.customized("  ")).isFalse();
	}

	@Test
	void aSavedChannelIsKeptAndNotTreatedAsMissing() {
		assertThat(NotificationDefaults.channel("EMAIL")).isEqualTo("EMAIL");
		assertThat(NotificationDefaults.channel("  EMAIL  ")).isEqualTo("EMAIL");
		assertThat(NotificationDefaults.customized("EMAIL")).isTrue();
		assertThat(NotificationDefaults.channel("SMS")).isEqualTo("SMS");
		assertThat(NotificationDefaults.customized("SMS")).isTrue();
	}
}
