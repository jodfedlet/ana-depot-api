package com.anadepot.core.delivery.model;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Haiti's administrative hierarchy as published by the dataset the API ships (departments, their communes, their communal sections), with the dataset's own identifiers and
 * spellings. Immutable and checked when built: identifiers are unique, every commune names an existing department, every section an existing commune, and the ten departments are
 * exactly the ten of {@link HaitiDepartment}. Relationships are decided by identifiers, never by names.
 */
public final class HaitiDivisions {

	public record Department(String id, String name, HaitiDepartment code) {
	}

	public record Commune(String id, String departmentId, String name) {
	}

	public record Section(String id, String communeId, String name) {
	}

	/** Where the data comes from, as the API must credit it (CC-BY-4.0). */
	public record Source(String name, String url, String license, String attribution, String revision, String retrieved, String sha256) {
	}

	private final Source source;
	private final Map<String, Department> departments = new LinkedHashMap<>();
	private final Map<String, Commune> communes = new LinkedHashMap<>();
	private final Map<String, Section> sections = new LinkedHashMap<>();
	private final Map<String, List<Commune>> communesByDepartment = new LinkedHashMap<>();
	private final Map<String, List<Section>> sectionsByCommune = new LinkedHashMap<>();

	public HaitiDivisions(Source source, List<Department> departments, List<Commune> communes, List<Section> sections) {
		this.source = source;
		var ids = new HashSet<String>();
		for (var d : departments) {
			requireNew(ids, d.id());
			requireName(d.name(), d.id());
			if (d.code() == null || !d.code().datasetId().equals(d.id())) {
				throw new IllegalArgumentException("Department " + d.id() + " is not one of the ten known departments");
			}
			this.departments.put(d.id(), d);
			communesByDepartment.put(d.id(), new java.util.ArrayList<>());
		}
		if (this.departments.size() != HaitiDepartment.values().length) {
			throw new IllegalArgumentException("Expected " + HaitiDepartment.values().length + " departments, found " + this.departments.size());
		}
		for (var c : communes) {
			requireNew(ids, c.id());
			requireName(c.name(), c.id());
			var siblings = communesByDepartment.get(c.departmentId());
			if (siblings == null) {
				throw new IllegalArgumentException("Commune " + c.id() + " names an unknown department " + c.departmentId());
			}
			siblings.add(c);
			this.communes.put(c.id(), c);
			sectionsByCommune.put(c.id(), new java.util.ArrayList<>());
		}
		for (var s : sections) {
			requireNew(ids, s.id());
			requireName(s.name(), s.id());
			var siblings = sectionsByCommune.get(s.communeId());
			if (siblings == null) {
				throw new IllegalArgumentException("Section " + s.id() + " names an unknown commune " + s.communeId());
			}
			siblings.add(s);
			this.sections.put(s.id(), s);
		}
		communesByDepartment.replaceAll((k, v) -> List.copyOf(v));
		sectionsByCommune.replaceAll((k, v) -> List.copyOf(v));
	}

	private static void requireNew(HashSet<String> ids, String id) {
		if (id == null || id.isBlank() || !ids.add(id)) {
			throw new IllegalArgumentException("Missing or repeated identifier: " + id);
		}
	}

	private static void requireName(String name, String id) {
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("No name for " + id);
		}
	}

	public Source source() {
		return source;
	}

	public List<Department> departments() {
		return List.copyOf(departments.values());
	}

	public List<Commune> communes() {
		return List.copyOf(communes.values());
	}

	public List<Section> sections() {
		return List.copyOf(sections.values());
	}

	public Optional<Department> department(String id) {
		return Optional.ofNullable(id == null ? null : departments.get(id));
	}

	public Department department(HaitiDepartment code) {
		return departments.get(code.datasetId());
	}

	public Optional<Commune> commune(String id) {
		return Optional.ofNullable(id == null ? null : communes.get(id));
	}

	public Optional<Section> section(String id) {
		return Optional.ofNullable(id == null ? null : sections.get(id));
	}

	/** Only the communes of this department (empty for an unknown one). */
	public List<Commune> communesOf(String departmentId) {
		return communesByDepartment.getOrDefault(departmentId, Collections.emptyList());
	}

	/** Only the communal sections of this commune (empty for an unknown one). */
	public List<Section> sectionsOf(String communeId) {
		return sectionsByCommune.getOrDefault(communeId, Collections.emptyList());
	}

	/** The commune of THIS department whose name compares equal ({@link PlaceName}): how addresses and zones written before the dataset are understood. */
	public Optional<Commune> communeNamed(String departmentId, String name) {
		var key = PlaceName.key(name);
		return key.isEmpty() ? Optional.empty() : communesOf(departmentId).stream().filter(c -> PlaceName.key(c.name()).equals(key)).findFirst();
	}
}
