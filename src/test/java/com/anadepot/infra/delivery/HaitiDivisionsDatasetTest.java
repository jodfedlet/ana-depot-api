package com.anadepot.infra.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.core.delivery.model.HaitiDepartment;
import com.anadepot.core.delivery.model.HaitiDivisions;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The shipped Haiti dataset (geo/haiti/hierarchy.json) is complete, consistent and loaded exactly as published. */
class HaitiDivisionsDatasetTest {

	private static final HaitiDivisions D = HaitiDivisionsConfig.load();

	@Test
	void allTenDepartments_withTheDatasetsSpelling() {
		assertThat(D.departments()).extracting(HaitiDivisions.Department::name)
				.containsExactlyInAnyOrder("Artibonite", "Centre", "Grande'Anse", "Nippes", "Nord", "Nord-Est", "Nord-Ouest", "Ouest", "Sud", "Sud-Est");
		assertThat(D.departments()).extracting(HaitiDivisions.Department::code).containsExactlyInAnyOrder(HaitiDepartment.values());
		for (var code : HaitiDepartment.values()) {
			assertThat(D.department(code).id()).isEqualTo(code.datasetId());
		}
	}

	@Test
	void countsMatchTheImportedDataset() throws Exception {
		assertThat(D.departments()).hasSize(10);
		assertThat(D.communes()).hasSize(140);
		assertThat(D.sections()).hasSize(570);
		// and the same counts read straight from the raw file, independently of the loader
		var raw = JsonMapper.builder().build().readTree(getClass().getClassLoader().getResourceAsStream(HaitiDivisionsConfig.DATASET)).path("data");
		var communes = Stream.of(raw).flatMap(d -> stream(d)).flatMap(d -> stream(d.path("commune"))).toList();
		assertThat(raw.size()).isEqualTo(10);
		assertThat(communes).hasSize(140);
		assertThat(communes.stream().mapToInt(c -> c.path("section").size()).sum()).isEqualTo(570);
		assertThat(D.communesOf("HT01")).hasSize(20);   // Ouest
		assertThat(D.communesOf("HT05")).hasSize(15);   // Artibonite
	}

	@Test
	void everyCommuneBelongsToAnExistingDepartment_andEverySectionToAnExistingCommune() {
		for (var c : D.communes()) {
			assertThat(D.department(c.departmentId())).as(c.id()).isPresent();
			assertThat(D.communesOf(c.departmentId())).contains(c);
		}
		for (var s : D.sections()) {
			assertThat(D.commune(s.communeId())).as(s.id()).isPresent();
			assertThat(D.sectionsOf(s.communeId())).contains(s);
		}
		assertThat(D.communes()).allSatisfy(c -> assertThat(D.sectionsOf(c.id())).as(c.name() + " has communal sections").isNotEmpty());
	}

	@Test
	void identifiersAreUniqueAcrossAllLevels() {
		var ids = new HashSet<String>();
		Stream.of(D.departments().stream().map(HaitiDivisions.Department::id), D.communes().stream().map(HaitiDivisions.Commune::id), D.sections().stream().map(HaitiDivisions.Section::id))
				.flatMap(s -> s).forEach(id -> assertThat(ids.add(id)).as("duplicate " + id).isTrue());
		assertThat(ids).hasSize(720);
	}

	@Test
	void gonaivesIsInArtibonite_neverInOuest() {
		var gonaives = D.communes().stream().filter(c -> c.name().equals("Gonaïves")).findFirst().orElseThrow();
		assertThat(gonaives.departmentId()).isEqualTo("HT05");
		assertThat(D.communesOf("HT01")).extracting(HaitiDivisions.Commune::name).doesNotContain("Gonaïves")
				.contains("Port-au-Prince", "Carrefour", "Delmas", "Pétion-Ville", "Tabarre");
		assertThat(D.communesOf("HT05")).extracting(HaitiDivisions.Commune::name).contains("Gonaïves", "Saint-Marc", "Dessalines", "Verrettes");
		assertThat(D.sectionsOf(gonaives.id())).isNotEmpty().allSatisfy(s -> assertThat(s.communeId()).isEqualTo(gonaives.id()));
		assertThat(D.communeNamed("HT05", "gonaives")).contains(gonaives);
		assertThat(D.communeNamed("HT01", "Gonaïves")).isEmpty();
	}

	@Test
	void provenanceIsRecorded() {
		var s = D.source();
		assertThat(s.license()).isEqualTo("CC-BY-4.0");
		assertThat(s.url()).isEqualTo("https://github.com/open-admin-data/haiti-administrative-divisions");
		assertThat(s.revision()).matches("[0-9a-f]{40}");
		assertThat(s.retrieved()).matches("\\d{4}-\\d{2}-\\d{2}");
		assertThat(s.sha256()).matches("[0-9a-f]{64}");
	}

	@Test
	void anInconsistentHierarchyIsRefused_neverPatchedUp() {
		var dep = D.departments();
		var ouestCommune = new HaitiDivisions.Commune("HT0111", "HT01", "Port-au-Prince");
		assertThatThrownBy(() -> new HaitiDivisions(D.source(), dep, List.of(new HaitiDivisions.Commune("X1", "HT99", "Nowhere")), List.of()))
				.hasMessageContaining("unknown department");
		assertThatThrownBy(() -> new HaitiDivisions(D.source(), dep, List.of(ouestCommune), List.of(new HaitiDivisions.Section("S1", "HT9999", "Nowhere"))))
				.hasMessageContaining("unknown commune");
		assertThatThrownBy(() -> new HaitiDivisions(D.source(), dep, List.of(ouestCommune, ouestCommune), List.of())).hasMessageContaining("repeated");
		assertThatThrownBy(() -> new HaitiDivisions(D.source(), dep.subList(0, 9), List.of(), List.of())).hasMessageContaining("Expected 10 departments");
	}

	private static Stream<JsonNode> stream(JsonNode array) {
		var list = new java.util.ArrayList<JsonNode>();
		array.forEach(list::add);
		return list.stream();
	}
}
