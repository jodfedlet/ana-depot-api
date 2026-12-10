package com.anadepot.infra.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.notification.model.NotificationType;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The account templates (welcome x3, invitation) in both languages, through the SAME shared layout as the reservation e-mails. No Spring, no database, no mail server. */
class AccountEmailRenderingTest {

	final EmailRenderer renderer = new EmailRenderer();

	static EmailView view(String locale, String name, String roleKey, String url) {
		return EmailView.account(locale, name, roleKey, url, new EmailView.Support("magasin@example.test", "+509 0000 0000"), "https://shop.example.test/conditions", null, "Ana Dépôt");
	}

	@ParameterizedTest
	@EnumSource(value = NotificationType.class, names = { "CUSTOMER_WELCOME", "STAFF_WELCOME", "ADMIN_WELCOME", "ACCOUNT_INVITATION" })
	void everyAccountMessageRendersInBothLanguagesWithTheSharedLayoutAndNoReservationWording(NotificationType type) {
		for (var locale : new String[] { "fr", "ht" }) {
			var r = renderer.render(type, view(locale, "Marie", "email.role.MANAGER", "https://shop.example.test/admin?lang=" + locale));
			assertThat(r.subject()).contains("Ana Dépôt").doesNotContain("{0}").doesNotContain("??").doesNotContain("null");
			assertThat(r.html()).startsWith("<!DOCTYPE html>").contains("#0b3732", "#b5441b", "charset=\"UTF-8\"", "Marie", "https://shop.example.test/admin?lang=" + locale, "magasin@example.test")
					.doesNotContain("<script", "??", "${", "#{", "ANA-").doesNotContain("réservation est", "rezèvasyon w lan");
			assertThat(r.text()).contains("Marie", "https://shop.example.test/admin?lang=" + locale).doesNotContain("<", "[(", "th:", "??", "null");
			assertThat(r.text().length()).isGreaterThan(120);
		}
	}

	@Test
	void theLanguageIsTheRecipientsAndNeverMixed() {
		var fr = renderer.render(NotificationType.CUSTOMER_WELCOME, view("fr", "Marie", null, null));
		var ht = renderer.render(NotificationType.CUSTOMER_WELCOME, view("ht", "Marie", null, null));
		assertThat(fr.subject()).isEqualTo("Bienvenue chez Ana Dépôt");
		assertThat(ht.subject()).isEqualTo("Byenvini nan Ana Dépôt");
		assertThat(fr.html()).contains("Bonjour Marie,", "Bienvenue").doesNotContain("Bonjou ").doesNotContain("Byenvini");
		assertThat(ht.html()).contains("Bonjou Marie,", "Byenvini").doesNotContain("Bonjour").doesNotContain("Bienvenue");
	}

	@Test
	void theRoleIsShownForStaffAndAdminAndTheMessageDiffersPerKind() {
		var admin = renderer.render(NotificationType.ADMIN_WELCOME, view("fr", "Ana", "email.role.OWNER", "https://shop.example.test/admin?lang=fr"));
		var staff = renderer.render(NotificationType.STAFF_WELCOME, view("fr", "Ana", "email.role.STAFF", "https://shop.example.test/admin?lang=fr"));
		var customer = renderer.render(NotificationType.CUSTOMER_WELCOME, view("fr", "Ana", null, "https://shop.example.test/account?lang=fr"));
		assertThat(admin.html()).contains("Votre rôle", "Propriétaire", "administrateur");
		assertThat(staff.html()).contains("Votre rôle", "Équipe").doesNotContain("Propriétaire");
		assertThat(customer.html()).doesNotContain("Votre rôle");
		assertThat(Arrays.asList(admin.subject(), staff.subject(), customer.subject())).doesNotHaveDuplicates();
	}

	@Test
	void nothingIsInventedWithoutAWebAddressAndTheNameIsEscaped() {
		var r = renderer.render(NotificationType.CUSTOMER_WELCOME, view("fr", "<img src=x onerror=alert(1)>", null, null));
		assertThat(r.html()).doesNotContain("<img").doesNotContain("href=\"null\"").contains("&lt;img", "Connectez-vous au site");
		assertThat(r.text()).contains("Connectez-vous au site");
		var anonymous = renderer.render(NotificationType.CUSTOMER_WELCOME, view("ht", "", null, null));
		assertThat(anonymous.html()).contains("Bonjou,");
	}
}
