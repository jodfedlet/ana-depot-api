package com.anadepot.infra.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** SEC-012 regression: an unverified guest's first name reaches store e-mail only when it looks like a name, never as a link or a sentence. */
class GreetingNameTest {

	@Test
	void realNamesAreKept() {
		assertThat(NotificationContentAssembler.greetingName("  Marie ")).isEqualTo("Marie");
		assertThat(NotificationContentAssembler.greetingName("Jean-Baptiste")).isEqualTo("Jean-Baptiste");
		assertThat(NotificationContentAssembler.greetingName("Wood-Mérilia   Anne")).isEqualTo("Wood-Mérilia Anne");
		assertThat(NotificationContentAssembler.greetingName("D’Haïti")).isEqualTo("D’Haïti");
	}

	@Test
	void linksAddressesDigitsAndLongTextGetTheGenericGreeting() {
		assertThat(NotificationContentAssembler.greetingName("https://evil.example/pay")).isEmpty();
		assertThat(NotificationContentAssembler.greetingName("evil.example")).isEmpty();
		assertThat(NotificationContentAssembler.greetingName("pay@evil.example")).isEmpty();
		assertThat(NotificationContentAssembler.greetingName("Call 509 3700 0000")).isEmpty();
		assertThat(NotificationContentAssembler.greetingName("Your account is locked, reply now to unlock it")).isEmpty();
		assertThat(NotificationContentAssembler.greetingName("<b>Marie</b>")).isEmpty();
		assertThat(NotificationContentAssembler.greetingName(null)).isEmpty();
		assertThat(NotificationContentAssembler.greetingName("   ")).isEmpty();
	}
}
