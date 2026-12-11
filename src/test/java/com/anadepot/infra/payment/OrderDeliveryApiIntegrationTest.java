package com.anadepot.infra.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.core.catalog.model.Product;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.settings.model.CheckoutSettings;
import com.anadepot.core.settings.service.CheckoutSettingsService;
import com.anadepot.core.shared.money.SupportedCurrency;
import com.anadepot.infra.reservation.ReservationHttpSupport;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import tools.jackson.databind.JsonNode;

/**
 * The online-store journeys over HTTP with the real security chain, use cases and PostgreSQL: delivery zones, fees computed by the server, cash on delivery, online prepayment, a failed
 * payment retried, and changing how to pay. The card provider is the deterministic FAKE of {@link OnlinePaymentIntegrationTest}: this proves nothing about real Stripe. Places and prices
 * are made up.
 */
@Import(OnlinePaymentIntegrationTest.Fake.class)
@TestPropertySource(properties = {
		"ana.stripe.webhook-secret=whsec_unit_test_only",
		"ana.rate-limit.enabled=false" })
class OrderDeliveryApiIntegrationTest extends ReservationHttpSupport {

	@Autowired OnlinePaymentIntegrationTest.FakeGateway gateway;
	@Autowired CheckoutSettingsService checkout;
	@Autowired com.anadepot.core.notification.repository.NotificationRepository notifications;

	Product mattress;
	String owner;
	String commune;

	@BeforeEach
	void setUp() {
		gateway.enabled = true;
		gateway.providerDown = false;
		gateway.eligible = Set.of(SupportedCurrency.USD, SupportedCurrency.HTG);
		ensurePickupAvailable();
		mattress = stockedMattress(200);
		owner = newStaffToken();
		commune = "Commune " + UUID.randomUUID().toString().substring(0, 8);
		settings(true, true, true);
	}

	/** The switches are global: leave the store as the other tests expect it. */
	@AfterEach
	void restore() {
		settings(false, true, false);
	}

	private void settings(boolean delivery, boolean cashAtPickup, boolean cashOnDelivery) {
		checkout.save(new CheckoutSettings(delivery, cashAtPickup, cashOnDelivery, null, null, null), checkout.get().version(), staff);
	}

	// ---- helpers ------------------------------------------------------------------------------------------------

	private static Map<String, Object> zoneBody(String name, String status, String commune, String htgFee, String minimum) {
		var rate = new LinkedHashMap<String, Object>();
		rate.put("currency", "HTG");
		rate.put("fee", htgFee);
		rate.put("minimumOrder", minimum);
		var body = new LinkedHashMap<String, Object>();
		body.put("name", name);
		body.put("status", status);
		body.put("areas", List.of(Map.of("department", "OUEST", "commune", commune)));
		body.put("rates", List.of(rate));
		body.put("minDays", 1);
		body.put("maxDays", 3);
		return body;
	}

	private JsonNode createZone(String fee) throws Exception {
		return body(post("/api/v1/admin/delivery/zones", zoneBody("Zone " + commune, "ACTIVE", commune, fee, null), owner, null).andExpect(status().isCreated()).andReturn());
	}

	private JsonNode quote(String inCommune, String currency) throws Exception {
		var body = new LinkedHashMap<String, Object>();
		body.put("lines", List.of(line(mattress, 1, currency)));
		if (inCommune != null) {
			body.put("delivery", Map.of("department", "OUEST", "commune", inCommune));
		}
		return body(post("/api/v1/store/checkout-quote", body, null, null).andExpect(status().isOk()).andReturn());
	}

	private Map<String, Object> deliveryOrder(String phone, String method, String fee, String currency) {
		var request = request(phone, line(mattress, 1, currency));
		var delivery = new LinkedHashMap<String, Object>();
		delivery.put("department", "OUEST");
		delivery.put("commune", commune);
		delivery.put("street", "12 rue de test");
		delivery.put("expectedFee", fee);
		request.put("delivery", delivery);
		if (method != null) {
			request.put("paymentMethod", method);
		}
		return request;
	}

	private record Order(String id, String reference, String phone) {
	}

	private Order place(Map<String, Object> request) throws Exception {
		var view = reserve(request, null);
		var phone = (String) ((Map<?, ?>) request.get("contact")).get("phone");
		return new Order(view.get("id").asString(), view.get("reference").asString(), phone);
	}

	private JsonNode lookup(Order o) throws Exception {
		return body(post("/api/v1/reservations/lookup", Map.of("reference", o.reference(), "phone", o.phone()), null, null).andExpect(status().isOk()).andReturn());
	}

	private JsonNode act(Order o, String action, Object body, int expected) throws Exception {
		var result = post("/api/v1/admin/reservations/" + o.id() + "/" + action, body == null ? Map.of() : body, owner, key()).andReturn();
		assertThat(result.getResponse().getStatus()).as(action + ": " + result.getResponse().getContentAsString()).isEqualTo(expected);
		return body(result);
	}

	private static List<String> texts(JsonNode array) {
		var out = new ArrayList<String>();
		array.forEach(n -> out.add(n.asString()));
		return out;
	}

	private long mails(Order o, NotificationType type) {
		return notifications.list(new com.anadepot.core.notification.model.NotificationQuery(null, null, UUID.fromString(o.id())), new com.anadepot.core.shared.PageRequest(0, 100)).items()
				.stream().filter(n -> n.type() == type).count();
	}

	private JsonNode startCheckout(Order o, String currency, int expected) throws Exception {
		var result = post("/api/v1/reservations/" + o.reference() + "/payments/checkout-session", Map.of("currency", currency, "phone", o.phone()), null, key()).andReturn();
		assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(expected);
		return body(result);
	}

	private void webhook(String type, JsonNode attempt, long amountMinor, String paymentStatus) throws Exception {
		var id = attempt.get("attemptId").asString();
		var payload = "{\"id\":\"evt_" + UUID.randomUUID() + "\",\"object\":\"event\",\"type\":\"" + type + "\",\"data\":{\"object\":{\"id\":\"cs_test_" + id
				+ "\",\"object\":\"checkout.session\",\"payment_intent\":\"pi_" + id + "\",\"amount_total\":" + amountMinor + ",\"currency\":\"usd\",\"payment_status\":\"" + paymentStatus
				+ "\",\"metadata\":{\"attempt_id\":\"" + id + "\"}}}}";
		long t = Instant.now().getEpochSecond();
		var mac = Mac.getInstance("HmacSHA256");
		mac.init(new SecretKeySpec("whsec_unit_test_only".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
		var signature = "t=" + t + ",v1=" + HexFormat.of().formatHex(mac.doFinal((t + "." + payload).getBytes(StandardCharsets.UTF_8)));
		mvc.perform(MockMvcRequestBuilders.post("/api/v1/webhooks/stripe").contentType(MediaType.APPLICATION_JSON).content(payload.getBytes(StandardCharsets.UTF_8))
				.header("Stripe-Signature", signature)).andExpect(status().isOk());
	}

	private int reserved() {
		return inventory.positionsOf(List.of(mattress.id())).get(mattress.id()).getFirst().reserved();
	}

	// ---- zones and quotes ---------------------------------------------------------------------------------------

	@Test
	void aZoneTheStoreCreatesPricesTheCheckout_andAChangedFeeShowsAtOnce() throws Exception {
		assertThat(quote(commune, "HTG").get("delivery").get("status").asString()).isEqualTo("OUTSIDE_AREA");
		assertThat(quote(commune, "HTG").get("total").isNull()).isTrue();

		var zone = createZone("500");
		var priced = quote(commune.toUpperCase(), "HTG");
		assertThat(priced.get("delivery").get("status").asString()).isEqualTo("AVAILABLE");
		assertThat(priced.get("delivery").get("fee").asString()).isEqualTo("500.00");
		assertThat(priced.get("subtotal").asString()).isEqualTo("25000.00");
		assertThat(priced.get("total").asString()).isEqualTo("25500.00");
		assertThat(texts(priced.get("paymentMethods"))).contains("CASH_ON_DELIVERY").doesNotContain("CASH_AT_PICKUP");
		assertThat(texts(quote(null, "HTG").get("paymentMethods"))).contains("CASH_AT_PICKUP").doesNotContain("CASH_ON_DELIVERY");
		assertThat(quote(commune, "USD").get("delivery").get("status").asString()).isEqualTo("CURRENCY_NOT_SERVED");

		var id = zone.get("id").asString();
		var changed = zoneBody("Zone " + commune, "ACTIVE", commune, "750", "30000");
		changed.put("version", zone.get("version").asLong());
		var saved = body(put("/api/v1/admin/delivery/zones/" + id, changed, owner).andExpect(status().isOk()).andReturn());
		assertThat(quote(commune, "HTG").get("delivery").get("status").asString()).isEqualTo("BELOW_MINIMUM");
		put("/api/v1/admin/delivery/zones/" + id, changed, owner).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("concurrent_update"));

		var paused = zoneBody("Zone " + commune, "PAUSED", commune, "750", null);
		paused.put("version", saved.get("version").asLong());
		put("/api/v1/admin/delivery/zones/" + id, paused, owner).andExpect(status().isOk());
		assertThat(quote(commune, "HTG").get("delivery").get("status").asString()).isEqualTo("ZONE_PAUSED");

		// one place, one live zone
		post("/api/v1/admin/delivery/zones", zoneBody("Other " + commune, "ACTIVE", commune, "100", null), owner, null)
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("zone_area_taken"));
		post("/api/v1/admin/delivery/zones", Map.of("name", "Empty " + commune, "status", "ACTIVE"), owner, null).andExpect(status().isUnprocessableContent());

		var current = body(get("/api/v1/admin/delivery/zones/" + id, owner).andExpect(status().isOk()).andReturn());
		send(MockMvcRequestBuilders.delete("/api/v1/admin/delivery/zones/" + id + "?version=" + current.get("version").asLong()), owner).andExpect(status().isNoContent());
	}

	@Test
	void theServerAloneDecidesTheFee_andADisabledOptionCannotBeOrdered() throws Exception {
		var zone = createZone("500");
		int before = reserved();
		post("/api/v1/reservations", deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "0", "HTG"), null, key())
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("delivery_fee_changed"));
		post("/api/v1/reservations", deliveryOrder(freshPhone(), null, "500", "HTG"), null, key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("payment_method_required"));
		var elsewhere = deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500", "HTG");
		((Map<String, Object>) elsewhere.get("delivery")).put("commune", "Nowhere " + commune);
		post("/api/v1/reservations", elsewhere, null, key()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("delivery_outside_area"));
		settings(true, true, false);
		post("/api/v1/reservations", deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500", "HTG"), null, key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("payment_method_unavailable"));
		settings(false, true, true);
		post("/api/v1/reservations", deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500", "HTG"), null, key())
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("delivery_unavailable"));
		var options = body(get("/api/v1/store/payment-options", null).andReturn());
		assertThat(options.get("fulfillment").get("delivery").asBoolean()).isFalse();
		options.get("methods").forEach(m -> assertThat(m.get("method").asString()).isNotEqualTo("CASH_ON_DELIVERY"));
		assertThat(reserved()).isEqualTo(before);
		assertThat(zone.get("totalOrders").asLong()).isZero();
	}

	// ---- cash on delivery ---------------------------------------------------------------------------------------

	@Test
	void cashOnDelivery_fromOrderToDelivered() throws Exception {
		var zone = createZone("500");
		var order = place(deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500.00", "HTG"));
		var view = lookup(order);
		assertThat(view.get("fulfillment").get("method").asString()).isEqualTo("DELIVERY");
		assertThat(view.get("fulfillment").get("delivery").get("fee").asString()).isEqualTo("500.00");
		assertThat(view.get("pickup").isNull()).isTrue();
		assertThat(view.get("paymentMethod").asString()).isEqualTo("CASH_ON_DELIVERY");
		assertThat(view.get("paymentStatus").asString()).isEqualTo("UNPAID");
		assertThat(view.get("itemsSubtotal").get(0).get("amount").asString()).isEqualTo("25000.00");
		assertThat(view.get("totals").get(0).get("amount").asString()).isEqualTo("25500.00");

		act(order, "accept", null, 200);
		var packed = act(order, "ready", null, 200);
		assertThat(packed.get("fulfillmentStatus").asString()).isEqualTo("READY_FOR_DISPATCH");
		assertThat(packed.get("expiresAt").isNull()).isTrue();
		assertThat(texts(packed.get("allowedActions"))).contains("DISPATCH").doesNotContain("COLLECT");
		assertThat(mails(order, NotificationType.RESERVATION_READY_FOR_PICKUP)).isZero();
		act(order, "collect", null, 409);

		act(order, "dispatch", null, 200);
		assertThat(mails(order, NotificationType.RESERVATION_OUT_FOR_DELIVERY)).isEqualTo(1);
		assertThat(lookup(order).get("fulfillment").get("status").asString()).isEqualTo("OUT_FOR_DELIVERY");
		act(order, "collect", null, 409);   // not paid yet

		var failed = act(order, "delivery-failed", Map.of("reason", "nobody at home"), 200);
		assertThat(failed.get("fulfillmentStatus").asString()).isEqualTo("READY_FOR_DISPATCH");
		act(order, "dispatch", null, 200);
		assertThat(mails(order, NotificationType.RESERVATION_OUT_FOR_DELIVERY)).isEqualTo(2);

		post("/api/v1/admin/reservations/" + order.id() + "/payments", Map.of("amount", "25500.00", "currency", "HTG", "method", "CASH_AT_PICKUP"), owner, key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("method_not_allowed"));
		var paid = body(post("/api/v1/admin/reservations/" + order.id() + "/payments", Map.of("amount", "25500.00", "currency", "HTG"), owner, key()).andExpect(status().isCreated()).andReturn());
		assertThat(paid.toString()).contains("CASH_ON_DELIVERY");
		var delivered = act(order, "collect", null, 200);
		assertThat(delivered.get("fulfillmentStatus").asString()).isEqualTo("DELIVERED");

		var after = lookup(order);
		assertThat(after.get("fulfillment").get("status").asString()).isEqualTo("DELIVERED");
		assertThat(after.get("paymentStatus").asString()).isEqualTo("PAID");
		var types = new ArrayList<String>();
		after.get("events").forEach(e -> types.add(e.get("type").asString()));
		assertThat(types).containsSubsequence("SUBMITTED", "ACCEPTED", "READY_FOR_PICKUP", "OUT_FOR_DELIVERY", "DELIVERY_FAILED", "OUT_FOR_DELIVERY", "COLLECTED");
		// the staff note on the failure is not shown to the customer
		assertThat(after.toString()).doesNotContain("nobody at home");

		var listed = body(get("/api/v1/admin/reservations?fulfillment=DELIVERY&paymentMethod=CASH_ON_DELIVERY&zoneId=" + zone.get("id").asString(), owner).andExpect(status().isOk()).andReturn());
		assertThat(listed.toString()).contains(order.reference());
		var used = body(get("/api/v1/admin/delivery/zones/" + zone.get("id").asString(), owner).andReturn());
		assertThat(used.get("totalOrders").asLong()).isEqualTo(1);
		assertThat(used.get("openOrders").asLong()).isZero();
		send(MockMvcRequestBuilders.delete("/api/v1/admin/delivery/zones/" + zone.get("id").asString() + "?version=" + used.get("version").asLong()), owner)
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("zone_in_use"));
	}

	// ---- online prepayment --------------------------------------------------------------------------------------

	@Test
	void payingOnlineAtOrderTime_thenDelivery_onlyAVerifiedProviderEventMarksItPaid() throws Exception {
		var zoneBody = zoneBody("Zone " + commune, "ACTIVE", commune, "500", null);
		zoneBody.put("rates", List.of(Map.of("currency", "USD", "fee", "5.00")));
		post("/api/v1/admin/delivery/zones", zoneBody, owner, null).andExpect(status().isCreated());
		var order = place(deliveryOrder(freshPhone(), "STRIPE_CHECKOUT", "5.00", "USD"));
		assertThat(lookup(order).get("canPayOnline").asBoolean()).isTrue();
		var attempt = startCheckout(order, "USD", 201);
		assertThat(attempt.get("amount").asString()).isEqualTo("185.00");
		assertThat(lookup(order).get("paymentStatus").asString()).isEqualTo("UNPAID");   // opening the provider's page proves nothing

		act(order, "accept", null, 200);
		act(order, "ready", null, 200);
		act(order, "dispatch", null, 409);   // unpaid goods do not leave unless the customer pays the driver

		webhook("checkout.session.completed", attempt, 18500, "paid");
		assertThat(lookup(order).get("paymentStatus").asString()).isEqualTo("PAID");
		var attempts = body(get("/api/v1/admin/payment-attempts?reservationId=" + order.id(), owner).andReturn());
		assertThat(attempts.toString()).contains("SUCCEEDED").doesNotContain("\"requiresAttention\":true");
		startCheckout(order, "USD", 409);   // never a second charge

		act(order, "dispatch", null, 200);
		act(order, "collect", null, 200);
		assertThat(lookup(order).get("fulfillment").get("status").asString()).isEqualTo("DELIVERED");
	}

	@Test
	void aPickupOrderPaidOnlineIsNotMarkedWithAPickupDeadline_andIsCollected() throws Exception {
		var phone = freshPhone();
		var request = request(phone, line(mattress, 1, "USD"));
		request.put("paymentMethod", "STRIPE_CHECKOUT");
		var order = place(request);
		var attempt = startCheckout(order, "USD", 201);
		webhook("checkout.session.completed", attempt, 18000, "paid");
		assertThat(lookup(order).get("canChangePayment").asBoolean()).isFalse();
		act(order, "accept", null, 200);
		var ready = act(order, "ready", null, 200);
		assertThat(ready.get("expiresAt").isNull()).isTrue();
		act(order, "collect", null, 200);
		assertThat(lookup(order).get("fulfillment").get("status").asString()).isEqualTo("PICKED_UP");
	}

	@Test
	void aFailedOnlinePayment_canBeRetriedOrReplaced_onTheSameOrder() throws Exception {
		int before = reserved();
		var request = request(freshPhone(), line(mattress, 1, "USD"));
		request.put("paymentMethod", "STRIPE_CHECKOUT");
		var order = place(request);
		var first = startCheckout(order, "USD", 201);
		webhook("checkout.session.async_payment_failed", first, 18000, "unpaid");
		assertThat(lookup(order).get("paymentStatus").asString()).isEqualTo("UNPAID");
		var second = startCheckout(order, "USD", 201);
		assertThat(second.get("attemptId").asString()).isNotEqualTo(first.get("attemptId").asString());

		post("/api/v1/reservations/" + order.reference() + "/payment-method", Map.of("phone", "30000000", "method", "PAY_LATER"), null, null)
				.andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("reservation_not_found"));
		post("/api/v1/reservations/" + order.reference() + "/payment-method", Map.of("phone", order.phone(), "method", "CASH_ON_DELIVERY"), null, null)
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("payment_method_unavailable"));
		var changed = body(post("/api/v1/reservations/" + order.reference() + "/payment-method", Map.of("phone", order.phone(), "method", "PAY_LATER"), null, null)
				.andExpect(status().isOk()).andReturn());
		assertThat(changed.get("paymentMethod").asString()).isEqualTo("CASH_AT_PICKUP");
		assertThat(changed.get("reference").asString()).isEqualTo(order.reference());
		assertThat(reserved()).isEqualTo(before + 1);   // one order, one stock hold
	}
}
