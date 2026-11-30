package com.anadepot.core.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.core.payment.model.HaitianPhone;
import com.anadepot.core.shared.DomainRuleViolation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The recipient number of MonCash / NatCash: Haitian numbers only, always stored as +509XXXXXXXX. */
class HaitianPhoneTest {

	@ParameterizedTest
	@ValueSource(strings = { "+50937123456", "+509 3712 3456", "+509-3712-3456", "00509 3712 3456", "509 3712 3456", "50937123456", "(509) 3712-3456", "3712 3456", "37123456", "3712-3456", "3712.3456",
			"  +509 37 12 34 56  ", "+(509) 37123456" })
	void everyReasonableFormattingOfAHaitianNumberIsNormalizedToTheCanonicalForm(String input) {
		assertThat(HaitianPhone.normalize(input)).isEqualTo("+50937123456");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "   ", "+509", "+509 3712 345", "+509 3712 34567", "3712345", "371234567", "+1 809 555 1234", "+33 6 12 34 56 78", "+508 3712 3456", "+510 3712 3456", "0050 3712 3456 78",
			"+509 0712 3456", "+509 1712 3456", "abcd efgh", "+509 3712 34ab", "++509 3712 3456", "509+37123456", "+509 3712 3456 ext 2", "37123456789", "(+509", "00 3712 3456", "+5093712345a" })
	void anythingElseIsRefusedInParticularOtherCountriesAndIncompleteNumbers(String input) {
		assertThat(HaitianPhone.tryNormalize(input)).as(input).isNull();
		assertThatThrownBy(() -> HaitianPhone.normalize(input)).isInstanceOfSatisfying(DomainRuleViolation.class, e -> assertThat(e.code()).isEqualTo("phone_invalid"));
	}

	@Test
	void nullIsNotANumber() {
		assertThat(HaitianPhone.tryNormalize(null)).isNull();
	}

	@Test
	void theCanonicalFormIsIdempotent() {
		var once = HaitianPhone.normalize("(509) 2812-3456");
		assertThat(HaitianPhone.normalize(once)).isEqualTo(once).isEqualTo("+50928123456");
	}
}
