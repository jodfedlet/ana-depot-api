package com.anadepot.infra.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.core.catalog.model.Product;
import com.anadepot.core.delivery.model.HaitiDivisions;
import com.anadepot.core.settings.model.CheckoutSettings;
import com.anadepot.core.settings.service.CheckoutSettingsService;
import com.anadepot.infra.reservation.ReservationHttpSupport;
import jakarta.persistence.EntityManagerFactory;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;

/**
 * Structured delivery addresses over HTTP with the real security chain and PostgreSQL: the Haiti hierarchy endpoint, identifiers checked by the server (Gonaïves is never in Ouest),
 * addresses abroad, the snapshot stored on the order, zones chosen from the dataset, and orders recorded before identifiers existed. Places are real (dataset), streets are made up.
 */
@TestPropertySource(properties = "ana.rate-limit.enabled=false")
class DeliveryAddressApiIntegrationTest extends ReservationHttpSupport {

	private static final String OUEST = "HT01";
	private static final String ARTIBONITE = "HT05";

	@Autowired CheckoutSettingsService checkout;
	@Autowired HaitiDivisions divisions;
	@Autowired EntityManagerFactory emf;

	Product mattress;
	String owner;
	String locality;
	HaitiDivisions.Commune gonaives;
	HaitiDivisions.Section gonaivesSection;
	HaitiDivisions.Commune delmas;

	@BeforeEach
	void setUp() {
		ensurePickupAvailable();
		mattress = stockedMattress(50);
		owner = newStaffToken();
		locality = "Quartier " + UUID.randomUUID().toString().substring(0, 8);
		gonaives = divisions.communeNamed(ARTIBONITE, "Gonaïves").orElseThrow();
		gonaivesSection = divisions.sectionsOf(gonaives.id()).getFirst();
		delmas = divisions.communeNamed(OUEST, "Delmas").orElseThrow();
		settings(true);
	}

	@AfterEach
	void restore() {
		settings(false);
	}

	private void settings(boolean delivery) {
		checkout.save(new CheckoutSettings(delivery, true, true, false, null, null, null), checkout.get().version(), staff);
	}

	/** A zone covering this test's neighbourhood of Gonaïves, chosen by the commune's dataset identifier. */
	private JsonNode gonaivesZone() throws Exception {
		var body = new LinkedHashMap<String, Object>();
		body.put("name", "Zone " + locality);
		body.put("status", "ACTIVE");
		body.put("areas", List.of(Map.of("department", "ARTIBONITE", "communeId", gonaives.id(), "locality", locality)));
		body.put("rates", List.of(Map.of("currency", "HTG", "fee", "300")));
		return body(post("/api/v1/admin/delivery/zones", body, owner, null).andExpect(status().isCreated()).andReturn());
	}

	private Map<String, Object> haitiAddress(String departmentId, String communeId, String sectionId) {
		var a = new LinkedHashMap<String, Object>();
		a.put("country", "HT");
		a.put("departmentId", departmentId);
		a.put("communeId", communeId);
		if (sectionId != null) {
			a.put("sectionId", sectionId);
		}
		a.put("locality", locality);
		a.put("street", "7, rue Louverture");
		a.put("landmark", "Face à la place d'Armes");
		a.put("directions", "Portail bleu");
		a.put("phone", "+509 3111 2222");
		return a;
	}

	private Map<String, Object> order(Map<String, Object> address, String fee) {
		var request = request(freshPhone(), line(mattress, 1, "HTG"));
		var delivery = new LinkedHashMap<>(address);
		delivery.put("expectedFee", fee);
		request.put("delivery", delivery);
		request.put("paymentMethod", "CASH_ON_DELIVERY");
		return request;
	}

	private JsonNode quote(Map<String, Object> destination) throws Exception {
		return body(post("/api/v1/store/checkout-quote", Map.of("lines", List.of(line(mattress, 1, "HTG")), "delivery", destination), null, null).andExpect(status().isOk()).andReturn());
	}

	// ---- the hierarchy ------------------------------------------------------------------------------------------

	@Test
	void theHierarchyIsPublic_complete_andCacheable() throws Exception {
		var result = get("/api/v1/store/geo/haiti", null).andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.containsString("max-age=86400"), org.hamcrest.Matchers.containsString("public"))))
				.andReturn();
		var tree = body(result);
		assertThat(tree.get("country").asString()).isEqualTo("HT");
		assertThat(tree.get("source").get("license").asString()).isEqualTo("CC-BY-4.0");
		assertThat(tree.get("departments")).hasSize(10);
		int communes = 0;
		int sections = 0;
		for (var d : tree.get("departments")) {
			communes += d.get("communes").size();
			for (var c : d.get("communes")) {
				sections += c.get("sections").size();
			}
		}
		assertThat(communes).isEqualTo(140);
		assertThat(sections).isEqualTo(570);
		var ouest = find(tree.get("departments"), OUEST);
		assertThat(names(ouest.get("communes"))).contains("Delmas", "Pétion-Ville").doesNotContain("Gonaïves");
		assertThat(names(find(tree.get("departments"), ARTIBONITE).get("communes"))).contains("Gonaïves");

		var etag = result.getResponse().getHeader("ETag");
		assertThat(etag).isNotBlank();
		send(MockMvcRequestBuilders.get("/api/v1/store/geo/haiti").header("If-None-Match", etag), null).andExpect(status().isNotModified());
	}

	// ---- Haiti: identifiers decided by the server ----------------------------------------------------------------

	@Test
	void aValidHaitianAddressIsPricedOrderedAndKeptOnTheOrder() throws Exception {
		gonaivesZone();
		var priced = quote(Map.of("country", "HT", "departmentId", ARTIBONITE, "communeId", gonaives.id(), "sectionId", gonaivesSection.id(), "locality", locality));
		assertThat(priced.get("delivery").get("status").asString()).isEqualTo("AVAILABLE");
		assertThat(priced.get("delivery").get("fee").asString()).isEqualTo("300.00");

		var request = order(haitiAddress(ARTIBONITE, gonaives.id(), gonaivesSection.id()), "300");
		var view = reserve(request, null);
		var reference = view.get("reference").asString();
		var customer = body(post("/api/v1/reservations/lookup", Map.of("reference", reference, "phone", ((Map<?, ?>) request.get("contact")).get("phone")), null, null)
				.andExpect(status().isOk()).andReturn());
		var staffView = body(get("/api/v1/admin/reservations/" + view.get("id").asString(), owner).andExpect(status().isOk()).andReturn());
		for (var delivery : List.of(customer.get("fulfillment").get("delivery"), staffView.get("delivery"))) {
			var a = delivery.get("address");
			assertThat(a.get("country").asString()).isEqualTo("HT");
			assertThat(a.get("departmentId").asString()).isEqualTo(ARTIBONITE);
			assertThat(a.get("departmentName").asString()).isEqualTo("Artibonite");
			assertThat(a.get("communeId").asString()).isEqualTo(gonaives.id());
			assertThat(a.get("communeName").asString()).isEqualTo("Gonaïves");
			assertThat(a.get("sectionId").asString()).isEqualTo(gonaivesSection.id());
			assertThat(a.get("sectionName").asString()).isEqualTo(gonaivesSection.name());
			assertThat(a.get("locality").asString()).isEqualTo(locality);
			assertThat(a.get("street").asString()).isEqualTo("7, rue Louverture");
			assertThat(a.get("landmark").asString()).isEqualTo("Face à la place d'Armes");
			assertThat(a.get("directions").asString()).isEqualTo("Portail bleu");
			assertThat(a.get("phone").asString()).isEqualTo("+509 3111 2222");
			assertThat(delivery.get("department").asString()).isEqualTo("ARTIBONITE");   // the former flat fields keep their meaning
			assertThat(delivery.get("commune").asString()).isEqualTo("Gonaïves");
		}
	}

	@Test
	void aCommuneOfAnotherDepartment_orASectionOfAnotherCommune_isRefused_andNothingIsHeld() throws Exception {
		gonaivesZone();
		var before = reserved();
		post("/api/v1/reservations", order(haitiAddress(OUEST, gonaives.id(), null), "300"), null, key()).andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.errors[0].field").value("delivery.communeId")).andExpect(jsonPath("$.errors[0].code").value("not_in_department"));
		var delmasSection = divisions.sectionsOf(delmas.id()).getFirst();
		post("/api/v1/reservations", order(haitiAddress(ARTIBONITE, gonaives.id(), delmasSection.id()), "300"), null, key()).andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.errors[0].field").value("delivery.sectionId")).andExpect(jsonPath("$.errors[0].code").value("not_in_commune"));
		post("/api/v1/reservations", order(haitiAddress("HT42", gonaives.id(), null), "300"), null, key()).andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.errors[0].field").value("delivery.departmentId")).andExpect(jsonPath("$.errors[0].code").value("invalid"));
		post("/api/v1/store/checkout-quote", Map.of("lines", List.of(line(mattress, 1, "HTG")), "delivery", Map.of("country", "HT", "departmentId", OUEST, "communeId", gonaives.id())),
				null, null).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].code").value("not_in_department"));
		assertThat(reserved()).isEqualTo(before);
	}

	@Test
	void missingRequiredFieldsAreNamed() throws Exception {
		var address = haitiAddress(ARTIBONITE, gonaives.id(), null);
		address.remove("locality");
		address.remove("street");
		var errors = body(post("/api/v1/reservations", order(address, "300"), null, key()).andExpect(status().isUnprocessableContent()).andReturn()).get("errors");
		assertThat(fields(errors)).contains("delivery.locality", "delivery.street");
		var abroad = new LinkedHashMap<String, Object>(Map.of("country", "FR", "street", "1 rue de Rivoli"));
		errors = body(post("/api/v1/reservations", order(abroad, "0"), null, key()).andExpect(status().isUnprocessableContent()).andReturn()).get("errors");
		assertThat(fields(errors)).containsExactly("delivery.city");
		errors = body(post("/api/v1/reservations", order(Map.of("country", "ZZ", "city", "X", "street", "Y"), "0"), null, key()).andExpect(status().isUnprocessableContent()).andReturn())
				.get("errors");
		assertThat(fields(errors)).containsExactly("delivery.country");
	}

	// ---- abroad --------------------------------------------------------------------------------------------------

	@Test
	void anAddressAbroadIsValidWithoutHaitianIdentifiers_andZonesDecideWhetherItIsServed() throws Exception {
		gonaivesZone();
		var abroad = Map.<String, Object>of("country", "CA", "region", "Québec", "city", "Montréal", "postalCode", "H2T 1S1");
		var priced = quote(abroad);
		assertThat(priced.get("delivery").get("status").asString()).isEqualTo("OUTSIDE_AREA");   // valid address, no zone covers it: nothing is invented
		var full = new LinkedHashMap<String, Object>(abroad);
		full.put("street", "5500 avenue du Parc");
		full.put("addressLine2", "App. 4");
		post("/api/v1/reservations", order(full, "300"), null, key()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("delivery_outside_area"));
	}

	// ---- zones are chosen from the dataset -------------------------------------------------------------------------

	@Test
	void aZoneCanOnlyNameACommuneOfItsDepartment() throws Exception {
		var body = new LinkedHashMap<String, Object>();
		body.put("name", "Wrong " + locality);
		body.put("status", "ACTIVE");
		body.put("areas", List.of(Map.of("department", "OUEST", "communeId", gonaives.id())));
		body.put("rates", List.of(Map.of("currency", "HTG", "fee", "300")));
		post("/api/v1/admin/delivery/zones", body, owner, null).andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.errors[0].field").value("areas[0].communeId")).andExpect(jsonPath("$.errors[0].code").value("not_in_department"));
		body.put("areas", List.of(Map.of("department", "OUEST", "commune", "Gonaïves")));
		post("/api/v1/admin/delivery/zones", body, owner, null).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.errors[0].field").value("areas[0].commune"));
		// a name typed the old way is matched to the dataset and stored with its identifier and official spelling
		body.put("areas", List.of(Map.of("department", "ARTIBONITE", "commune", "gonaives", "locality", locality)));
		var saved = body(post("/api/v1/admin/delivery/zones", body, owner, null).andExpect(status().isCreated()).andReturn());
		var area = saved.get("areas").get(0);
		assertThat(area.get("communeId").asString()).isEqualTo(gonaives.id());
		assertThat(area.get("commune").asString()).isEqualTo("Gonaïves");
	}

	// ---- compatibility -------------------------------------------------------------------------------------------

	@Test
	void theFormerRequestShapeStillOrders_andAnOrderRecordedWithoutIdentifiersStillReads() throws Exception {
		gonaivesZone();
		var legacy = new LinkedHashMap<String, Object>(Map.of("department", "ARTIBONITE", "commune", "Gonaives", "locality", locality, "street", "3 rue Vernet"));
		var request = order(legacy, "300");
		var view = reserve(request, null);
		var staffView = body(get("/api/v1/admin/reservations/" + view.get("id").asString(), owner).andExpect(status().isOk()).andReturn());
		assertThat(staffView.get("delivery").get("address").get("communeId").asString()).isEqualTo(gonaives.id());

		// an order from before V33: its commune was typed, so it has no identifier (and no section)
		var em = emf.createEntityManager();
		try {
			em.getTransaction().begin();
			em.createQuery("update ReservationEntity r set r.deliveryCommuneId = null, r.deliverySectionId = null, r.deliverySectionName = null, r.deliveryCommune = 'gonaives' where r.id = :id")
					.setParameter("id", UUID.fromString(view.get("id").asString())).executeUpdate();
			em.getTransaction().commit();
		} finally {
			em.close();
		}
		var old = body(get("/api/v1/admin/reservations/" + view.get("id").asString(), owner).andExpect(status().isOk()).andReturn()).get("delivery");
		assertThat(old.get("address").get("communeId").isNull()).isTrue();
		assertThat(old.get("address").get("communeName").asString()).isEqualTo("gonaives");
		assertThat(old.get("address").get("departmentName").asString()).isEqualTo("Artibonite");
		assertThat(old.get("commune").asString()).isEqualTo("gonaives");
		var customer = body(post("/api/v1/reservations/lookup", Map.of("reference", view.get("reference").asString(), "phone", ((Map<?, ?>) request.get("contact")).get("phone")), null, null)
				.andExpect(status().isOk()).andReturn());
		assertThat(customer.get("fulfillment").get("delivery").get("fee").asString()).isEqualTo("300.00");
	}

	// ---- helpers -------------------------------------------------------------------------------------------------

	private int reserved() {
		return inventory.positionsOf(List.of(mattress.id())).get(mattress.id()).getFirst().reserved();
	}

	private static JsonNode find(JsonNode array, String id) {
		for (var n : array) {
			if (n.get("id").asString().equals(id)) {
				return n;
			}
		}
		throw new AssertionError("no " + id);
	}

	private static List<String> names(JsonNode array) {
		var out = new java.util.ArrayList<String>();
		array.forEach(n -> out.add(n.get("name").asString()));
		return out;
	}

	private static List<String> fields(JsonNode errors) {
		var out = new java.util.ArrayList<String>();
		errors.forEach(n -> out.add(n.get("field").asString()));
		return out;
	}
}
