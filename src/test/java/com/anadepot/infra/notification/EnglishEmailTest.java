package com.anadepot.infra.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.shared.Languages;
import com.anadepot.core.shared.LocalizedText;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** English is a full language of the messages: no key may fall back to the French default bundle. */
class EnglishEmailTest {

	private static Properties bundle(String name) throws IOException {
		var properties = new Properties();
		try (var in = EnglishEmailTest.class.getResourceAsStream("/email/" + name)) {
			properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
		}
		return properties;
	}

	@Test
	void everyLanguageHasEveryMessage() throws IOException {
		var french = bundle("messages_fr.properties").stringPropertyNames();
		assertThat(bundle("messages_en.properties").stringPropertyNames()).containsExactlyInAnyOrderElementsOf(french);
		assertThat(bundle("messages_ht.properties").stringPropertyNames()).containsExactlyInAnyOrderElementsOf(french);
	}

	@Test
	void anAccountMessageIsWrittenInEnglish() {
		var view = EmailView.account("en", "Mary", "email.role.MANAGER", "https://shop.example.test/admin?lang=en", new EmailView.Support(null, null), null, null, "Ana Dépôt");
		var rendered = new EmailRenderer().render(NotificationType.STAFF_WELCOME, view);
		assertThat(rendered.subject()).isEqualTo("Welcome to the Ana Dépôt team");
		assertThat(rendered.html()).contains("Hello Mary,", "Your role", "Manager", "https://shop.example.test/admin?lang=en").doesNotContain("Bonjour", "Bonjou ", "??");
	}

	@Test
	void amountsDatesAndDaysFollowTheLanguage() {
		var amount = Money.of("25000.00", SupportedCurrency.HTG);
		assertThat(EmailFormat.money(amount, "en")).isEqualTo("25,000.00\u00a0HTG");
		assertThat(EmailFormat.money(amount, "fr")).isEqualTo("25\u00a0000,00\u00a0HTG");
		assertThat(EmailFormat.date(Instant.parse("2026-12-09T15:00:00Z"), "en")).isEqualTo("9 December 2026");
		assertThat(EmailFormat.day(1, "en")).isEqualTo("Monday");
	}

	@Test
	void storeContentWithoutEnglishFallsBackToFrench() {
		var name = new LocalizedText(Map.of("ht", "Chèz", "fr", "Chaise"));
		assertThat(name.in("en")).isEqualTo("Chaise");
		assertThat(name.in("ht")).isEqualTo("Chèz");
		assertThat(Languages.of("de")).isEqualTo("fr");
		assertThat(Languages.of(null)).isEqualTo("fr");
	}
}
