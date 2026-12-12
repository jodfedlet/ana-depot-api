package com.anadepot.core.delivery.model;

import com.anadepot.core.shared.DomainRuleViolation;

/**
 * One place in Haiti a zone covers: a whole department, one commune of it, or one locality (neighbourhood) of a commune. {@code communeId} is the commune's identifier in the
 * administrative dataset (staff choose communes from it); areas saved before the dataset existed have only the typed name, and are compared by name. Zones never cover an address
 * outside Haiti.
 */
public record CoverageArea(HaitiDepartment department, String communeId, String commune, String locality) {

	public CoverageArea {
		if (department == null) {
			throw new DomainRuleViolation("area_invalid", "A covered area names its department");
		}
		communeId = blankToNull(communeId);
		commune = blankToNull(commune);
		locality = blankToNull(locality);
		if (communeId != null && commune == null) {
			throw new DomainRuleViolation("area_invalid", "A commune identifier comes with the commune's name");
		}
		if (locality != null && commune == null) {
			throw new DomainRuleViolation("area_invalid", "A locality needs its commune");
		}
		if (commune != null && (commune.length() > 80 || PlaceName.key(commune).isEmpty()) || locality != null && (locality.length() > 80 || PlaceName.key(locality).isEmpty())) {
			throw new DomainRuleViolation("area_invalid", "Commune and locality names are 1 to 80 characters");
		}
	}

	/** A whole department or a commune or locality given by name only (areas written before the dataset, and tests). */
	public CoverageArea(HaitiDepartment department, String commune, String locality) {
		this(department, null, commune, locality);
	}

	/** Two areas with the same key are the same place, however they were typed. */
	public String key() {
		return department.name() + "|" + PlaceName.key(commune) + "|" + PlaceName.key(locality);
	}

	/** 0 = does not cover the address; otherwise 1 department, 2 commune, 3 locality (the most specific wins). */
	public int match(DeliveryAddress address) {
		if (address.department() == null || department != address.department()) {
			return 0;
		}
		if (commune == null) {
			return 1;
		}
		boolean sameCommune = communeId != null && address.communeId() != null ? communeId.equals(address.communeId())
				: PlaceName.key(commune).equals(PlaceName.key(address.commune()));
		if (!sameCommune) {
			return 0;
		}
		if (locality == null) {
			return 2;
		}
		return PlaceName.key(locality).equals(PlaceName.key(address.locality())) ? 3 : 0;
	}

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}
}
