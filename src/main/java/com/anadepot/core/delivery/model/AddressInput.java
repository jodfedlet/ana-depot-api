package com.anadepot.core.delivery.model;

import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * An address as a client sent it, before anything is trusted. {@link #resolve} checks it against the ISO country list and the Haitian dataset and returns the address, or records one
 * {@link FieldIssue} per problem (field {@code <prefix>.<name>}). Relationships are decided HERE, from identifiers: a commune of another department or a section of another commune is
 * refused, whatever the client displayed.
 * <p>
 * Haiti: {@code departmentId} and {@code communeId} required, {@code sectionId} optional, {@code locality} and {@code street} required to order. Other countries: {@code city} required,
 * {@code street} required to order; Haitian identifiers are not asked for (and ignored if sent). Requests written before countries existed ({@code department} = HAITI_DEPARTMENT enum
 * name, {@code commune} = a name) are read as Haiti, the commune being looked up by name inside that department.
 */
public record AddressInput(String country, String departmentId, String communeId, String sectionId, String department, String commune, String locality, String street,
		String addressLine2, String landmark, String region, String city, String district, String postalCode, String directions, String phone) {

	/** QUOTE: the place is enough to price delivery. ORDER: everything the courier needs. */
	public enum Purpose {
		QUOTE, ORDER
	}

	public static final int NAME_MAX = 80;
	public static final int STREET_MAX = 200;
	public static final int LINE2_MAX = 120;
	public static final int LANDMARK_MAX = 200;
	public static final int DIRECTIONS_MAX = 500;
	private static final Pattern POSTAL_CODE = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9 -]{0,14}[A-Za-z0-9])?");
	private static final Pattern PHONE_CHARS = Pattern.compile("[0-9 ()./+-]{1,32}");

	/** Field codes: required, invalid, too_long, not_in_department (commune of another department), not_in_commune (section of another commune). */
	public DeliveryAddress resolve(HaitiDivisions divisions, String prefix, Purpose purpose, List<FieldIssue> issues) {
		int before = issues.size();
		var at = prefix.isEmpty() ? "" : prefix + ".";
		boolean order = purpose == Purpose.ORDER;
		var code = country == null || country.isBlank() ? (has(department) ? IsoCountries.HAITI : null) : country.strip();
		if (code == null) {
			issues.add(new FieldIssue(at + "country", "required"));
			return null;
		}
		if (!IsoCountries.isAssigned(code)) {
			issues.add(new FieldIssue(at + "country", "invalid"));
			return null;
		}
		text(at + "street", street, STREET_MAX, order, issues);
		text(at + "landmark", landmark, LANDMARK_MAX, false, issues);
		text(at + "directions", directions, DIRECTIONS_MAX, false, issues);
		phone(at + "phone", issues);
		if (IsoCountries.HAITI.equals(code)) {
			var place = haitiPlace(divisions, at, issues);
			text(at + "locality", locality, NAME_MAX, order, issues);
			return issues.size() > before || place == null ? null : DeliveryAddress.inHaiti(place, locality, street, landmark, directions, phone);
		}
		text(at + "city", city, NAME_MAX, true, issues);
		text(at + "region", region, NAME_MAX, false, issues);
		text(at + "district", district, NAME_MAX, false, issues);
		text(at + "addressLine2", addressLine2, LINE2_MAX, false, issues);
		if (has(postalCode) && !POSTAL_CODE.matcher(postalCode.strip()).matches()) {
			issues.add(new FieldIssue(at + "postalCode", "invalid"));
		}
		return issues.size() > before ? null : new DeliveryAddress(code, null, region, city, district, postalCode, null, street, addressLine2, landmark, directions, phone);
	}

	private HaitiPlace haitiPlace(HaitiDivisions divisions, String at, List<FieldIssue> issues) {
		HaitiDivisions.Department dep = null;
		if (has(departmentId)) {
			dep = divisions.department(departmentId.strip()).orElse(null);
			if (dep == null) {
				issues.add(new FieldIssue(at + "departmentId", "invalid"));
			}
		} else if (has(department)) {
			try {
				dep = divisions.department(HaitiDepartment.valueOf(department.strip().toUpperCase(Locale.ROOT)));
			} catch (IllegalArgumentException e) {
				issues.add(new FieldIssue(at + "department", "invalid"));
			}
		} else {
			issues.add(new FieldIssue(at + "departmentId", "required"));
		}
		HaitiDivisions.Commune com = null;
		if (has(communeId)) {
			com = divisions.commune(communeId.strip()).orElse(null);
			if (com == null) {
				issues.add(new FieldIssue(at + "communeId", "invalid"));
			} else if (dep != null && !com.departmentId().equals(dep.id())) {
				issues.add(new FieldIssue(at + "communeId", "not_in_department"));
				com = null;
			}
		} else if (has(commune)) {
			if (commune.strip().length() > NAME_MAX) {
				issues.add(new FieldIssue(at + "commune", "too_long"));
			} else if (dep != null) {
				com = divisions.communeNamed(dep.id(), commune).orElse(null);
				if (com == null) {
					issues.add(new FieldIssue(at + "commune", "invalid"));   // not a commune of THIS department
				}
			}
		} else {
			issues.add(new FieldIssue(at + "communeId", "required"));
		}
		HaitiDivisions.Section sec = null;
		if (has(sectionId)) {
			sec = divisions.section(sectionId.strip()).orElse(null);
			if (sec == null) {
				issues.add(new FieldIssue(at + "sectionId", "invalid"));
			} else if (com != null && !sec.communeId().equals(com.id())) {
				issues.add(new FieldIssue(at + "sectionId", "not_in_commune"));
				sec = null;
			}
		}
		return dep == null || com == null ? null : HaitiPlace.of(dep, com, sec);
	}

	private void phone(String field, List<FieldIssue> issues) {
		if (!has(phone)) {
			return;
		}
		var digits = phone.replaceAll("\\D", "").length();
		if (!PHONE_CHARS.matcher(phone.strip()).matches() || digits < 6 || digits > 15) {
			issues.add(new FieldIssue(field, "invalid"));
		}
	}

	private static boolean has(String s) {
		return s != null && !s.isBlank();
	}

	/** Required/too_long/invalid (control characters other than line breaks). */
	public static void text(String field, String value, int max, boolean required, List<FieldIssue> issues) {
		if (value == null || value.isBlank()) {
			if (required) {
				issues.add(new FieldIssue(field, "required"));
			}
		} else if (value.strip().length() > max) {
			issues.add(new FieldIssue(field, "too_long"));
		} else if (value.chars().anyMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\r')) {
			issues.add(new FieldIssue(field, "invalid"));
		}
	}

	/** Personal data: never printed. */
	@Override
	public String toString() {
		return "AddressInput[redacted]";
	}
}
