package com.anadepot.core.delivery.model;

import com.anadepot.core.shared.DomainRuleViolation;

/** One place a zone covers: a whole department, one commune of it, or one locality of a commune. */
public record CoverageArea(HaitiDepartment department, String commune, String locality) {

	public CoverageArea {
		if (department == null) {
			throw new DomainRuleViolation("area_invalid", "A covered area names its department");
		}
		commune = blankToNull(commune);
		locality = blankToNull(locality);
		if (locality != null && commune == null) {
			throw new DomainRuleViolation("area_invalid", "A locality needs its commune");
		}
		if (commune != null && (commune.length() > 80 || PlaceName.key(commune).isEmpty()) || locality != null && (locality.length() > 80 || PlaceName.key(locality).isEmpty())) {
			throw new DomainRuleViolation("area_invalid", "Commune and locality names are 1 to 80 characters");
		}
	}

	/** Two areas with the same key are the same place, however they were typed. */
	public String key() {
		return department.name() + "|" + PlaceName.key(commune) + "|" + PlaceName.key(locality);
	}

	/** 0 = does not cover the address; otherwise 1 department, 2 commune, 3 locality (the most specific wins). */
	public int match(DeliveryAddress address) {
		if (department != address.department()) {
			return 0;
		}
		if (commune == null) {
			return 1;
		}
		if (!PlaceName.key(commune).equals(PlaceName.key(address.commune()))) {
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
