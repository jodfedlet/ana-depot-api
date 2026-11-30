package com.anadepot.core.payment.model;

import com.anadepot.core.shared.DomainRuleViolation;

/**
 * A Haitian telephone number in its canonical form {@code +509XXXXXXXX} (country code 509 and an eight-digit subscriber number whose first digit is 2-9).
 * Accepted inputs: {@code +509 3712 3456}, {@code 00509-3712-3456}, {@code 509 37123456}, {@code (509) 3712-3456} and the local {@code 3712 3456}. Spaces, hyphens, dots and
 * parentheses are ignored. Anything else (another country code, too few or too many digits, letters) is refused: arbitrary international numbers are never accepted.
 */
public final class HaitianPhone {

	public static final String COUNTRY_CODE = "509";

	private HaitianPhone() {
	}

	/** The canonical number, or {@link DomainRuleViolation} {@code phone_invalid}. */
	public static String normalize(String input) {
		var normalized = tryNormalize(input);
		if (normalized == null) {
			throw new DomainRuleViolation("phone_invalid", "Enter a Haitian number such as +509 3712 3456 (country code 509 and eight digits)");
		}
		return normalized;
	}

	/** The canonical number, or null when the input is not a valid Haitian number. */
	public static String tryNormalize(String input) {
		if (input == null) {
			return null;
		}
		var s = input.strip();
		if (s.isEmpty() || !s.matches("[0-9 ()\\-.+]+")) {
			return null;
		}
		boolean plus = s.startsWith("+");
		if (s.indexOf('+', 1) >= 0 || (plus && s.length() == 1)) {
			return null;
		}
		var digits = s.replaceAll("[^0-9]", "");
		String subscriber;
		if (plus || digits.startsWith("00")) {
			var international = plus ? digits : digits.substring(2);
			if (!international.startsWith(COUNTRY_CODE) || international.length() != COUNTRY_CODE.length() + 8) {
				return null;
			}
			subscriber = international.substring(COUNTRY_CODE.length());
		} else if (digits.length() == 8) {
			subscriber = digits;
		} else if (digits.length() == COUNTRY_CODE.length() + 8 && digits.startsWith(COUNTRY_CODE)) {
			subscriber = digits.substring(COUNTRY_CODE.length());
		} else {
			return null;
		}
		if (!subscriber.matches("[2-9][0-9]{7}")) {
			return null;
		}
		return "+" + COUNTRY_CODE + subscriber;
	}
}
