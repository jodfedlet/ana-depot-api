package com.anadepot.core.delivery.model;

import com.anadepot.core.shared.DomainRuleViolation;

/**
 * Where in Haiti, as the administrative dataset names it: department, commune and (optionally) communal section, each with its dataset identifier and its name as it was at ordering
 * time (snapshots: a later dataset update never rewrites an order). {@code communeId} is null only for orders placed before the dataset existed, which recorded a typed name.
 */
public record HaitiPlace(HaitiDepartment department, String departmentId, String departmentName, String communeId, String commune, String sectionId, String section) {

	public HaitiPlace {
		if (department == null || commune == null || commune.isBlank()) {
			throw new DomainRuleViolation("address_invalid", "A Haitian address names its department and commune");
		}
		departmentId = departmentId == null ? department.datasetId() : departmentId;
		commune = commune.strip();
		if ((sectionId == null) != (section == null)) {
			throw new DomainRuleViolation("address_invalid", "A communal section has an identifier and a name");
		}
	}

	/** From identifiers the dataset already confirmed belong together. */
	public static HaitiPlace of(HaitiDivisions.Department d, HaitiDivisions.Commune c, HaitiDivisions.Section s) {
		return new HaitiPlace(d.code(), d.id(), d.name(), c.id(), c.name(), s == null ? null : s.id(), s == null ? null : s.name());
	}
}
