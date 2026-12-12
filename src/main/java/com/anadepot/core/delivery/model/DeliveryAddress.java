package com.anadepot.core.delivery.model;

import com.anadepot.core.shared.DomainRuleViolation;

/**
 * Where an order goes: WHERE only (how it is received and what it costs are the zones' business). {@code country} is an ISO 3166-1 alpha-2 code.
 * <ul>
 * <li>Haiti ({@code HT}): {@code haiti} holds department, commune and optional communal section from the dataset; {@code locality} is the neighbourhood.</li>
 * <li>Any other country: no Haitian division; {@code city} is required, {@code region}, {@code district} and {@code postalCode} are optional.</li>
 * </ul>
 * {@code street} holds the street and number, {@code addressLine2} the apartment or building, {@code landmark} a well-known place nearby, {@code directions} the instructions for the
 * courier and {@code phone} a number to call at delivery when it is not the order's contact phone. For a fee preview only the place is known, so {@code street} may be null there:
 * {@link #requireComplete()} is called before an order is accepted. Validation of identifiers against the dataset happens in {@link AddressInput}.
 */
public record DeliveryAddress(String country, HaitiPlace haiti, String region, String city, String district, String postalCode, String locality, String street, String addressLine2,
		String landmark, String directions, String phone) {

	public DeliveryAddress {
		if (!IsoCountries.isAssigned(country)) {
			throw new DomainRuleViolation("address_invalid", "A delivery address names its country by ISO 3166-1 code");
		}
		region = blankToNull(region);
		city = blankToNull(city);
		district = blankToNull(district);
		postalCode = blankToNull(postalCode);
		locality = blankToNull(locality);
		street = blankToNull(street);
		addressLine2 = blankToNull(addressLine2);
		landmark = blankToNull(landmark);
		directions = blankToNull(directions);
		phone = blankToNull(phone);
		if (IsoCountries.HAITI.equals(country)) {
			if (haiti == null) {
				throw new DomainRuleViolation("address_invalid", "A Haitian address names its department and commune");
			}
		} else if (haiti != null || city == null) {
			throw new DomainRuleViolation("address_invalid", "An address outside Haiti names its city and no Haitian division");
		}
	}

	/** An address in Haiti, as orders placed before the country was asked recorded it. */
	public static DeliveryAddress inHaiti(HaitiPlace place, String locality, String street, String landmark, String directions, String phone) {
		return new DeliveryAddress(IsoCountries.HAITI, place, null, null, null, null, locality, street, null, landmark, directions, phone);
	}

	public boolean inHaiti() {
		return haiti != null;
	}

	/** The Haitian department, or null outside Haiti. */
	public HaitiDepartment department() {
		return haiti == null ? null : haiti.department();
	}

	/** The commune's name in Haiti, the city elsewhere. */
	public String commune() {
		return haiti == null ? city : haiti.commune();
	}

	public String communeId() {
		return haiti == null ? null : haiti.communeId();
	}

	public DeliveryAddress requireComplete() {
		if (street == null) {
			throw new DomainRuleViolation("address_invalid", "The street and address details are required for delivery");
		}
		return this;
	}

	/** Field by field, for an idempotency fingerprint (the record's toString is redacted). */
	public String fingerprint() {
		var h = haiti;
		return String.join("|", country, h == null ? "" : h.departmentId(), h == null ? "" : String.valueOf(h.communeId()), h == null ? "" : String.valueOf(h.sectionId()),
				String.valueOf(region), String.valueOf(city), String.valueOf(district), String.valueOf(postalCode), String.valueOf(locality), String.valueOf(street),
				String.valueOf(addressLine2), String.valueOf(landmark), String.valueOf(directions), String.valueOf(phone));
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

	/** Personal data: never printed. */
	@Override
	public String toString() {
		return "DeliveryAddress[redacted]";
	}
}
