package com.anadepot.infra.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.delivery.model.AddressInput;
import com.anadepot.core.delivery.model.AddressInput.Purpose;
import com.anadepot.core.delivery.model.DeliveryAddress;
import com.anadepot.core.delivery.model.HaitiDepartment;
import com.anadepot.core.delivery.model.HaitiDivisions;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Server-side address rules against the real dataset: relationships come from identifiers, never from what the client displayed. */
class AddressInputTest {

	private static final HaitiDivisions D = HaitiDivisionsConfig.load();
	private static final String ARTIBONITE = "HT05";
	private static final String OUEST = "HT01";
	private static final HaitiDivisions.Commune GONAIVES = D.communeNamed(ARTIBONITE, "Gonaïves").orElseThrow();
	private static final HaitiDivisions.Commune DELMAS = D.communeNamed(OUEST, "Delmas").orElseThrow();

	private static AddressInput haiti(String dep, String commune, String section) {
		return new AddressInput("HT", dep, commune, section, null, null, "Raboteau", "12, rue Christophe", null, "Près de la cathédrale", null, null, null, null, "Sonner deux fois",
				"+509 3700 0000");
	}

	private static AddressInput abroad(String country, String city, String street) {
		return new AddressInput(country, null, null, null, null, null, null, street, "Apt 4B", null, "Quebec", city, "Plateau", "H2T 1S1", null, null);
	}

	private record Result(DeliveryAddress address, List<FieldIssue> issues) {
	}

	private static Result resolve(AddressInput input, Purpose purpose) {
		var issues = new ArrayList<FieldIssue>();
		return new Result(input.resolve(D, "delivery", purpose, issues), issues);
	}

	@Test
	void aValidHaitianAddressIsAccepted_withTheDatasetsNamesAsSnapshots() {
		var section = D.sectionsOf(GONAIVES.id()).getFirst();
		var r = resolve(haiti(ARTIBONITE, GONAIVES.id(), section.id()), Purpose.ORDER);
		assertThat(r.issues()).isEmpty();
		var h = r.address().haiti();
		assertThat(r.address().country()).isEqualTo("HT");
		assertThat(h.department()).isEqualTo(HaitiDepartment.ARTIBONITE);
		assertThat(h.departmentName()).isEqualTo("Artibonite");
		assertThat(h.commune()).isEqualTo("Gonaïves");
		assertThat(h.sectionId()).isEqualTo(section.id());
		assertThat(h.section()).isEqualTo(section.name());
		assertThat(r.address().locality()).isEqualTo("Raboteau");
		assertThat(r.address().landmark()).isEqualTo("Près de la cathédrale");
		assertThat(r.address().phone()).isEqualTo("+509 3700 0000");
	}

	@Test
	void theCommunalSectionIsOptional() {
		assertThat(resolve(haiti(ARTIBONITE, GONAIVES.id(), null), Purpose.ORDER).issues()).isEmpty();
	}

	@Test
	void anUnknownDepartmentIsRefused() {
		assertThat(resolve(haiti("HT99", GONAIVES.id(), null), Purpose.ORDER).issues()).contains(new FieldIssue("delivery.departmentId", "invalid"));
		assertThat(resolve(haiti("Ouest", DELMAS.id(), null), Purpose.ORDER).issues()).contains(new FieldIssue("delivery.departmentId", "invalid"));   // a name is not an identifier
	}

	@Test
	void aCommuneOfAnotherDepartmentIsRefused_gonaivesIsNotInOuest() {
		var r = resolve(haiti(OUEST, GONAIVES.id(), null), Purpose.ORDER);
		assertThat(r.address()).isNull();
		assertThat(r.issues()).containsExactly(new FieldIssue("delivery.communeId", "not_in_department"));
	}

	@Test
	void aSectionOfAnotherCommuneIsRefused() {
		var delmasSection = D.sectionsOf(DELMAS.id()).getFirst();
		var r = resolve(haiti(ARTIBONITE, GONAIVES.id(), delmasSection.id()), Purpose.ORDER);
		assertThat(r.address()).isNull();
		assertThat(r.issues()).containsExactly(new FieldIssue("delivery.sectionId", "not_in_commune"));
		assertThat(resolve(haiti(ARTIBONITE, GONAIVES.id(), "HT0000-99"), Purpose.ORDER).issues()).containsExactly(new FieldIssue("delivery.sectionId", "invalid"));
	}

	@Test
	void requiredHaitianFields() {
		var empty = new AddressInput("HT", null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
		assertThat(resolve(empty, Purpose.ORDER).issues()).extracting(FieldIssue::field)
				.containsExactlyInAnyOrder("delivery.departmentId", "delivery.communeId", "delivery.locality", "delivery.street");
		// pricing only needs the place
		var place = new AddressInput("HT", OUEST, DELMAS.id(), null, null, null, null, null, null, null, null, null, null, null, null, null);
		assertThat(resolve(place, Purpose.QUOTE).issues()).isEmpty();
		assertThat(resolve(place, Purpose.ORDER).issues()).extracting(FieldIssue::field).containsExactlyInAnyOrder("delivery.locality", "delivery.street");
	}

	@Test
	void anAddressOutsideHaitiIsAccepted_withoutAnyHaitianIdentifier() {
		var r = resolve(abroad("CA", "Montréal", "5500 avenue du Parc"), Purpose.ORDER);
		assertThat(r.issues()).isEmpty();
		assertThat(r.address().inHaiti()).isFalse();
		assertThat(r.address().department()).isNull();
		assertThat(r.address().city()).isEqualTo("Montréal");
		assertThat(r.address().postalCode()).isEqualTo("H2T 1S1");
		assertThat(r.address().addressLine2()).isEqualTo("Apt 4B");
		// Haitian identifiers sent by mistake are not required, not checked and not kept
		var mixed = new AddressInput("US", OUEST, GONAIVES.id(), "nope", null, null, null, "1 Main St", null, null, null, "Miami", null, "33101", null, null);
		var m = resolve(mixed, Purpose.ORDER);
		assertThat(m.issues()).isEmpty();
		assertThat(m.address().haiti()).isNull();
	}

	@Test
	void requiredFieldsOutsideHaiti_andTheirFormats() {
		assertThat(resolve(abroad("FR", " ", null), Purpose.ORDER).issues()).extracting(FieldIssue::field).containsExactlyInAnyOrder("delivery.city", "delivery.street");
		assertThat(resolve(abroad("FR", "Paris", null), Purpose.QUOTE).issues()).isEmpty();
		var noPostalConvention = new AddressInput("JM", null, null, null, null, null, null, "2 Hope Road", null, null, null, "Kingston", null, null, null, null);
		assertThat(resolve(noPostalConvention, Purpose.ORDER).issues()).isEmpty();   // no region, district or postal code needed
		var badPostal = new AddressInput("US", null, null, null, null, null, null, "1 Main St", null, null, null, "Miami", null, "33101<>", null, null);
		assertThat(resolve(badPostal, Purpose.ORDER).issues()).containsExactly(new FieldIssue("delivery.postalCode", "invalid"));
	}

	@Test
	void theCountryMustBeAnIsoCode() {
		assertThat(resolve(abroad(null, "Paris", "1 rue"), Purpose.ORDER).issues()).containsExactly(new FieldIssue("delivery.country", "required"));
		for (var bad : List.of("XX", "ht", "HTI", "Haïti")) {
			assertThat(resolve(abroad(bad, "Paris", "1 rue"), Purpose.ORDER).issues()).as(bad).containsExactly(new FieldIssue("delivery.country", "invalid"));
		}
	}

	@Test
	void theFormerRequestShapeIsStillUnderstood_andResolvedToTheDataset() {
		var legacy = new AddressInput(null, null, null, null, "OUEST", "petion ville", null, null, null, null, null, null, null, null, null, null);
		var r = resolve(legacy, Purpose.QUOTE);
		assertThat(r.issues()).isEmpty();
		assertThat(r.address().country()).isEqualTo("HT");
		assertThat(r.address().haiti().commune()).isEqualTo("Pétion-Ville");
		assertThat(r.address().communeId()).isEqualTo(D.communeNamed(OUEST, "Pétion-Ville").orElseThrow().id());
		var wrongDepartment = new AddressInput(null, null, null, null, "OUEST", "Gonaïves", null, null, null, null, null, null, null, null, null, null);
		assertThat(resolve(wrongDepartment, Purpose.QUOTE).issues()).containsExactly(new FieldIssue("delivery.commune", "invalid"));
		var invented = new AddressInput(null, null, null, null, "OUEST", "Commune 1234", null, null, null, null, null, null, null, null, null, null);
		assertThat(resolve(invented, Purpose.QUOTE).issues()).containsExactly(new FieldIssue("delivery.commune", "invalid"));
	}

	@Test
	void lengthsAndPhone() {
		var longStreet = new AddressInput("HT", OUEST, DELMAS.id(), null, null, null, "Delmas 33", "x".repeat(201), null, null, null, null, null, null, null, "abc");
		assertThat(resolve(longStreet, Purpose.ORDER).issues()).containsExactlyInAnyOrder(new FieldIssue("delivery.street", "too_long"), new FieldIssue("delivery.phone", "invalid"));
	}
}
