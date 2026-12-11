package com.anadepot.core.delivery.model;

import com.anadepot.core.shared.DomainRuleViolation;

/**
 * Where an order goes. {@code street} holds the street and address details; {@code locality} (neighbourhood) and {@code directions} are optional. The recipient's name and phone are the order's
 * contact. For a fee preview only the department, commune and locality are known, so {@code street} may be null there: {@link #requireComplete()} is called before an order is accepted.
 */
public record DeliveryAddress(HaitiDepartment department, String commune, String locality, String street, String directions) {

	public DeliveryAddress {
		if (department == null || commune == null || commune.isBlank()) {
			throw new DomainRuleViolation("address_invalid", "A delivery address names its department and commune");
		}
		commune = commune.strip();
		locality = blankToNull(locality);
		street = blankToNull(street);
		directions = blankToNull(directions);
	}

	public DeliveryAddress requireComplete() {
		if (street == null) {
			throw new DomainRuleViolation("address_invalid", "The street and address details are required for delivery");
		}
		return this;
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
