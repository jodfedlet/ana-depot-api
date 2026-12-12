package com.anadepot.infra.reservation;

import com.anadepot.core.delivery.model.DeliveryAddress;

/**
 * An order's delivery address as recorded (customer and staff views). {@code country}: ISO 3166-1 alpha-2. Haiti: {@code departmentId/departmentName}, {@code communeId/communeName}
 * ({@code communeId} null for orders placed before the dataset), optional {@code sectionId/sectionName}, {@code locality}. Elsewhere: {@code region}, {@code city}, {@code district},
 * {@code postalCode}, {@code addressLine2}. Both: {@code street}, {@code landmark}, {@code directions}, {@code phone} (a delivery phone other than the contact's, if given).
 */
public record DeliveryAddressView(String country, String departmentId, String departmentName, String communeId, String communeName, String sectionId, String sectionName,
		String locality, String region, String city, String district, String postalCode, String street, String addressLine2, String landmark, String directions, String phone) {

	static DeliveryAddressView of(DeliveryAddress a) {
		var h = a.haiti();
		return new DeliveryAddressView(a.country(), h == null ? null : h.departmentId(), h == null ? null : h.departmentName(), h == null ? null : h.communeId(),
				h == null ? null : h.commune(), h == null ? null : h.sectionId(), h == null ? null : h.section(), a.locality(), a.region(), a.city(), a.district(), a.postalCode(),
				a.street(), a.addressLine2(), a.landmark(), a.directions(), a.phone());
	}

	/** Personal data: never printed. */
	@Override
	public String toString() {
		return "DeliveryAddressView[redacted]";
	}
}
