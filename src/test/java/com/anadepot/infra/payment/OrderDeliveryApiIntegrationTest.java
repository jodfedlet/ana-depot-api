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
	/** A neighbourhood of Delmas no other test uses: zones cover (Ouest, Delmas, locality), so tests never share a zone. Communes come from the dataset; localities are free text. */
	String locality;

	@BeforeEach
	void setUp() {
		gateway.enabled = true;
		gateway.providerDown = false;
		gateway.eligible = Set.of(SupportedCurrency.USD, SupportedCurrency.HTG);
		gateway.calls.set(0);
		ensurePickupAvailable();
		mattress = stockedMattress(200);
		owner = newStaffToken();
		locality = "Quartier " + UUID.randomUUID().toString().substring(0, 8);
		settings(true, true, true);
	}

	/** The switches are global: leave the store as the other tests expect it. */
	@AfterEach
	void restore() {
		settings(false, true, false);
		ensurePickupAvailable();
	}

	private void settings(boolean delivery, boolean cashAtPickup, boolean cashOnDelivery) {
		settings(delivery, cashAtPickup, cashOnDelivery, true);
	}

	private void settings(boolean delivery, boolean cashAtPickup, boolean cashOnDelivery, boolean card) {
		checkout.save(new CheckoutSettings(delivery, cashAtPickup, cashOnDelivery, card, null, null, null), checkout.get().version(), staff);
	}

	// ---- helpers ------------------------------------------------------------------------------------------------

	private static Map<String, Object> zoneBody(String name, String status, String locality, String htgFee, String minimum) {
		var rate = new LinkedHashMap<String, Object>();
		rate.put("currency", "HTG");
		rate.put("fee", htgFee);
		rate.put("minimumOrder", minimum);
		var body = new LinkedHashMap<String, Object>();
		body.put("name", name);
		body.put("status", status);
		body.put("areas", List.of(Map.of("department", "OUEST", "commune", "Delmas", "locality", locality)));
		body.put("rates", List.of(rate));
		body.put("minDays", 1);
		body.put("maxDays", 3);
		return body;
	}

	private JsonNode createZone(String fee) throws Exception {
		return body(post("/api/v1/admin/delivery/zones", zoneBody("Zone " + locality, "ACTIVE", locality, fee, null), owner, null).andExpect(status().isCreated()).andReturn());
	}

	private JsonNode quote(String inLocality, String currency) throws Exception {
		var body = new LinkedHashMap<String, Object>();
		body.put("lines", List.of(line(mattress, 1, currency)));
		if (inLocality != null) {
			body.put("delivery", Map.of("department", "OUEST", "commune", "Delmas", "locality", inLocality));
		}
		return body(post("/api/v1/store/checkout-quote", body, null, null).andExpect(status().isOk()).andReturn());
	}

	private Map<String, Object> deliveryOrder(String phone, String method, String fee, String currency) {
		var request = request(phone, line(mattress, 1, currency));
		var delivery = new LinkedHashMap<String, Object>();
		delivery.put("department", "OUEST");
		delivery.put("commune", "Delmas");
		delivery.put("locality", locality);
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
		assertThat(quote(locality, "HTG").get("delivery").get("status").asString()).isEqualTo("OUTSIDE_AREA");
		assertThat(quote(locality, "HTG").get("total").isNull()).isTrue();

		var zone = createZone("500");
		var priced = quote(locality.toUpperCase(), "HTG");
		assertThat(priced.get("delivery").get("status").asString()).isEqualTo("AVAILABLE");
		assertThat(priced.get("delivery").get("fee").asString()).isEqualTo("500.00");
		assertThat(priced.get("subtotal").asString()).isEqualTo("25000.00");
		assertThat(priced.get("total").asString()).isEqualTo("25500.00");
		assertThat(texts(priced.get("paymentMethods"))).contains("CASH_ON_DELIVERY").doesNotContain("CASH_AT_PICKUP");
		assertThat(texts(quote(null, "HTG").get("paymentMethods"))).contains("CASH_AT_PICKUP").doesNotContain("CASH_ON_DELIVERY");
		assertThat(quote(locality, "USD").get("delivery").get("status").asString()).isEqualTo("CURRENCY_NOT_SERVED");

		var id = zone.get("id").asString();
		var changed = zoneBody("Zone " + locality, "ACTIVE", locality, "750", "30000");
		changed.put("version", zone.get("version").asLong());
		var saved = body(put("/api/v1/admin/delivery/zones/" + id, changed, owner).andExpect(status().isOk()).andReturn());
		assertThat(quote(locality, "HTG").get("delivery").get("status").asString()).isEqualTo("BELOW_MINIMUM");
		put("/api/v1/admin/delivery/zones/" + id, changed, owner).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("concurrent_update"));

		var paused = zoneBody("Zone " + locality, "PAUSED", locality, "750", null);
		paused.put("version", saved.get("version").asLong());
		put("/api/v1/admin/delivery/zones/" + id, paused, owner).andExpect(status().isOk());
		assertThat(quote(locality, "HTG").get("delivery").get("status").asString()).isEqualTo("ZONE_PAUSED");

		// one locality, one live zone (KEEP)
		post("/api/v1/admin/delivery/zones", zoneBody("Other " + locality, "ACTIVE", locality, "100", null), owner, null)
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("zone_area_taken"));
		post("/api/v1/admin/delivery/zones", Map.of("name", "Empty " + locality, "status", "ACTIVE"), owner, null).andExpect(status().isUnprocessableContent());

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
		((Map<String, Object>) elsewhere.get("delivery")).put("locality", "Nowhere " + locality);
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

	@Test
	void aPlacedOrderKeepsItsDeliveryFee_whenTheZoneIsChangedLater() throws Exception {
		var zone = createZone("500");
		var order = place(deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500", "HTG"));
		var changed = zoneBody("Zone " + locality, "ACTIVE", locality, "750", null);
		changed.put("version", zone.get("version").asLong());
		put("/api/v1/admin/delivery/zones/" + zone.get("id").asString(), changed, owner).andExpect(status().isOk());
		assertThat(quote(locality, "HTG").get("delivery").get("fee").asString()).isEqualTo("750.00");   // new orders pay the new fee
		var customerView = lookup(order).toString();
		var staffView = body(get("/api/v1/admin/reservations/" + order.id(), owner).andExpect(status().isOk()).andReturn()).toString();
		for (var view : List.of(customerView, staffView)) {
			assertThat(view).contains("500.00").contains("25500.00").doesNotContain("750.00").doesNotContain("26000.00");   // the order keeps the fee it was placed with
		}
	}

	@Test
	void aDeliveryAddressThatIsIncomplete_isRefusedAndNothingIsHeld() throws Exception {
		createZone("500");
		int before = reserved();
		for (var field : List.of("street", "commune", "department", "locality")) {
			for (var blank : new boolean[] { false, true }) {
				var request = deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500", "HTG");
				var delivery = (Map<String, Object>) request.get("delivery");
				if (blank) {
					delivery.put(field, "   ");
				} else {
					delivery.remove(field);
				}
				post("/api/v1/reservations", request, null, key()).andExpect(status().is4xxClientError());
			}
		}
		assertThat(reserved()).isEqualTo(before);
	}

	private Map<String, Long> openWork() throws Exception {
		var counts = new LinkedHashMap<String, Long>();
		body(get("/api/v1/admin/reports/overview", owner).andExpect(status().isOk()).andReturn()).get("openWork").properties().forEach(e -> counts.put(e.getKey(), e.getValue().asLong()));
		return counts;
	}

	@Test
	void theOverviewCountsWhatOpenOrdersAreWaitingFor_throughDeliveryFailureAndRetry() throws Exception {
		createZone("500");
		var start = openWork();
		assertThat(start).containsKeys("unpaid", "paid", "readyForPickup", "readyForDispatch", "outForDelivery", "deliveryRetry");
		var order = place(deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500", "HTG"));
		var placed = openWork();
		assertThat(placed.get("unpaid")).isEqualTo(start.get("unpaid") + 1);   // an order to pay on receipt is waiting for its payment
		act(order, "accept", null, 200);
		act(order, "ready", null, 200);
		assertThat(openWork().get("readyForDispatch")).isEqualTo(start.get("readyForDispatch") + 1);
		act(order, "dispatch", null, 200);
		var out = openWork();
		assertThat(out.get("outForDelivery")).isEqualTo(start.get("outForDelivery") + 1);
		assertThat(out.get("readyForDispatch")).isEqualTo(start.get("readyForDispatch"));
		act(order, "delivery-failed", Map.of("reason", "nobody at home"), 200);
		var failed = openWork();
		assertThat(failed.get("deliveryRetry")).isEqualTo(start.get("deliveryRetry") + 1);   // waiting for a new attempt, and said apart from a first dispatch
		assertThat(failed.get("readyForDispatch")).isEqualTo(start.get("readyForDispatch") + 1);
		act(order, "dispatch", null, 200);
		post("/api/v1/admin/reservations/" + order.id() + "/payments", Map.of("amount", "25500.00", "currency", "HTG"), owner, key()).andExpect(status().isCreated());
		assertThat(openWork().get("paid")).isEqualTo(start.get("paid") + 1);
		act(order, "collect", null, 200);
		assertThat(openWork()).isEqualTo(start);   // delivered and paid: nothing is waiting any more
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
		assertThat(mails(order, NotificationType.RESERVATION_DELIVERY_FAILED)).as("the customer is told when a delivery attempt failed").isEqualTo(1);
		act(order, "dispatch", null, 200);
		assertThat(mails(order, NotificationType.RESERVATION_OUT_FOR_DELIVERY)).isEqualTo(2);
		// a second failed attempt is announced again (each attempt is its own event), and a refused action sends nothing
		act(order, "delivery-failed", Map.of("reason", "gate locked"), 200);
		assertThat(mails(order, NotificationType.RESERVATION_DELIVERY_FAILED)).isEqualTo(2);
		act(order, "delivery-failed", Map.of("reason", "not out for delivery any more"), 409);
		assertThat(mails(order, NotificationType.RESERVATION_DELIVERY_FAILED)).as("a refused action emits no message").isEqualTo(2);
		act(order, "dispatch", null, 200);
		assertThat(mails(order, NotificationType.RESERVATION_OUT_FOR_DELIVERY)).isEqualTo(3);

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
		var zoneBody = zoneBody("Zone " + locality, "ACTIVE", locality, "500", null);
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

	// ---- both ways of paying exist side by side -------------------------------------------------------------------

	/** In a request, cash at pickup is {@code PAY_LATER} (or no method at all); the order then reads {@code CASH_AT_PICKUP}. */
	private Map<String, Object> pickupOrder(String method, String currency) {
		var request = request(freshPhone(), line(mattress, 1, currency));
		if (method != null) {
			request.put("paymentMethod", method);
		}
		return request;
	}

	/** An order the customer pays on receipt: placed, trackable, held once, UNPAID, and the card provider was never involved. */
	private Order placedToPayLater(Map<String, Object> request, String expectedMethod) throws Exception {
		int before = reserved();
		var order = place(request);
		var view = lookup(order);
		assertThat(view.get("status").asString()).isEqualTo("PENDING_REVIEW");
		assertThat(view.get("paymentMethod").asString()).isEqualTo(expectedMethod);
		assertThat(view.get("paymentStatus").asString()).isEqualTo("UNPAID");
		assertThat(reserved()).isEqualTo(before + 1);
		assertThat(gateway.calls.get()).isZero();
		assertThat(body(get("/api/v1/admin/payment-attempts?reservationId=" + order.id(), owner).andReturn()).get("items").size()).isZero();
		return order;
	}

	private void refused(Map<String, Object> request, String code) throws Exception {
		int before = reserved();
		var result = post("/api/v1/reservations", request, null, key()).andReturn();
		assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isBetween(400, 499);
		assertThat(body(result).get("code").asString()).isEqualTo(code);
		assertThat(reserved()).isEqualTo(before);
	}

	private List<String> offeredMethods() throws Exception {
		var methods = new ArrayList<String>();
		body(get("/api/v1/store/payment-options", null).andExpect(status().isOk()).andReturn()).get("methods").forEach(m -> methods.add(m.get("method").asString()));
		return methods;
	}

	@Test
	void thePopularSortRanksProductsByUnitsSoldInOrdersThatStood() throws Exception {
		var category = com.anadepot.testsupport.TestData.category().category();
		catalog.saveCategory(category);
		java.util.function.Supplier<Product> stockedProduct = () -> {
			var p = catalog.saveProduct(com.anadepot.testsupport.TestData.product(category.id(), com.anadepot.core.catalog.model.ProductStatus.ACTIVE,
					com.anadepot.testsupport.TestData.price(com.anadepot.testsupport.TestData.htg("100.00"), null, 1)), staff);
			inventory.register(p.id(), null, true, 100, null, staff.userId());
			return p;
		};
		var none = stockedProduct.get();
		var one = stockedProduct.get();
		var three = stockedProduct.get();
		var cancelled = stockedProduct.get();
		place(request(freshPhone(), line(one, 1, "HTG")));
		place(request(freshPhone(), line(three, 4, "HTG")));
		var dropped = place(request(freshPhone(), line(cancelled, 5, "HTG")));
		act(dropped, "cancel", Map.of("reason", "test"), 200);   // an order that did not stand does not count
		var ids = new ArrayList<String>();
		body(get("/api/v1/products?category=" + category.slug() + "&sort=popular&size=12", null).andExpect(status().isOk()).andReturn()).get("items").forEach(n -> ids.add(n.get("id").asString()));
		// most units first, and only products somebody ordered: neither the unsold one nor the one whose order did not stand
		assertThat(ids).containsExactly(three.id().toString(), one.id().toString());
		assertThat(ids).doesNotContain(none.id().toString(), cancelled.id().toString());
		get("/api/v1/products?sort=trending", null).andExpect(status().isUnprocessableContent());
	}

	@Test
	void cashAtPickup_isAnOrderToPayOnCollection_notAPaymentThatFailed() throws Exception {
		assertThat(offeredMethods()).contains("STRIPE_CHECKOUT", "CASH_AT_PICKUP");   // both ways are offered together
		var order = placedToPayLater(pickupOrder("PAY_LATER", "HTG"), "CASH_AT_PICKUP");
		placedToPayLater(pickupOrder(null, "HTG"), "CASH_AT_PICKUP");   // a pickup order with no method named is cash at pickup, as before
		act(order, "accept", null, 200);
		act(order, "ready", null, 200);
		act(order, "collect", null, 409);   // goods are not handed over unpaid
		post("/api/v1/admin/reservations/" + order.id() + "/payments", Map.of("amount", "25000.00", "currency", "HTG"), owner, key()).andExpect(status().isCreated());
		act(order, "collect", null, 200);
		assertThat(lookup(order).get("paymentStatus").asString()).isEqualTo("PAID");
		assertThat(gateway.calls.get()).isZero();
	}

	@Test
	void withNoOnlineProviderAtAll_ordersArePlacedForCashAtPickupAndCashOnDelivery() throws Exception {
		createZone("500");
		gateway.enabled = false;   // MonCash and NatCash are off too: this context has no receipt storage
		var options = body(get("/api/v1/store/payment-options", null).andExpect(status().isOk()).andReturn());
		assertThat(options.get("onlineStatus").asString()).isEqualTo("DISABLED");
		assertThat(options.get("manualMethods").size()).isZero();
		assertThat(options.get("summary").asString()).isNotEqualTo("NONE");
		assertThat(offeredMethods()).containsExactlyInAnyOrder("CASH_AT_PICKUP", "CASH_ON_DELIVERY");
		assertThat(texts(quote(null, "HTG").get("paymentMethods"))).containsExactly("CASH_AT_PICKUP");
		assertThat(texts(quote(locality, "HTG").get("paymentMethods"))).containsExactly("CASH_ON_DELIVERY");
		placedToPayLater(pickupOrder("PAY_LATER", "HTG"), "CASH_AT_PICKUP");
		placedToPayLater(deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500.00", "HTG"), "CASH_ON_DELIVERY");
		refused(pickupOrder("STRIPE_CHECKOUT", "USD"), "payment_method_unavailable");
	}

	@Test
	void whileTheCardProviderCannotBeReached_cashOrdersGoThrough() throws Exception {
		createZone("500");
		gateway.providerDown = true;
		assertThat(offeredMethods()).containsExactlyInAnyOrder("CASH_AT_PICKUP", "CASH_ON_DELIVERY");
		assertThat(texts(quote(null, "HTG").get("paymentMethods"))).containsExactly("CASH_AT_PICKUP");
		placedToPayLater(pickupOrder("PAY_LATER", "HTG"), "CASH_AT_PICKUP");
		placedToPayLater(deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500.00", "HTG"), "CASH_ON_DELIVERY");
		refused(pickupOrder("STRIPE_CHECKOUT", "USD"), "payment_method_unavailable");
	}

	@Test
	void staffSwitchEachPaymentMethodOnItsOwn_cardIncluded() throws Exception {
		var current = body(get("/api/v1/admin/settings/checkout", owner).andExpect(status().isOk()).andReturn());
		assertThat(current.get("cardPayments").asBoolean()).isTrue();
		var off = body(put("/api/v1/admin/settings/checkout", Map.of("deliveryEnabled", true, "cashAtPickup", true, "cashOnDelivery", false, "cardPayments", false,
				"version", current.get("version").asLong()), owner).andExpect(status().isOk()).andReturn());
		assertThat(off.get("cardPayments").asBoolean()).isFalse();
		assertThat(off.get("card").get("status").asString()).isEqualTo("AVAILABLE");   // the provider's own state is still reported
		assertThat(offeredMethods()).containsExactly("CASH_AT_PICKUP");
		assertThat(body(get("/api/v1/store/payment-options", null).andReturn()).get("online").isNull()).isTrue();
		refused(pickupOrder("STRIPE_CHECKOUT", "USD"), "payment_method_unavailable");

		// a client that does not know the switch leaves it as it is
		var kept = body(put("/api/v1/admin/settings/checkout", Map.of("deliveryEnabled", true, "cashAtPickup", false, "cashOnDelivery", true,
				"version", off.get("version").asLong()), owner).andExpect(status().isOk()).andReturn());
		assertThat(kept.get("cardPayments").asBoolean()).isFalse();
		assertThat(offeredMethods()).containsExactly("CASH_ON_DELIVERY");
		settings(true, false, false, true);
		assertThat(offeredMethods()).containsExactly("STRIPE_CHECKOUT");   // online only is possible too
	}

	@Test
	void switchingCardOffStopsNewCardPaymentsButStillRecordsMoneyAlreadyOnItsWay() throws Exception {
		var order = place(pickupOrder("STRIPE_CHECKOUT", "USD"));
		var attempt = startCheckout(order, "USD", 201);
		settings(true, true, true, false);
		post("/api/v1/reservations/" + order.reference() + "/payments/checkout-session", Map.of("currency", "USD", "phone", order.phone()), null, key())
				.andExpect(jsonPath("$.code").value("online_payment_unavailable"));
		webhook("checkout.session.completed", attempt, 18000, "paid");
		assertThat(lookup(order).get("paymentStatus").asString()).isEqualTo("PAID");
	}

	@Test
	void methodsAndWaysOfReceivingThatDoNotGoTogetherAreRefused() throws Exception {
		createZone("500");
		refused(pickupOrder("CASH_ON_DELIVERY", "HTG"), "payment_method_unavailable");
		refused(deliveryOrder(freshPhone(), "PAY_LATER", "500.00", "HTG"), "payment_method_required");   // "pay at the store" is not a way to pay for a delivery
		refused(pickupOrder("MONCASH", "HTG"), "payment_method_unavailable");
		gateway.eligible = Set.of(SupportedCurrency.USD);
		refused(pickupOrder("STRIPE_CHECKOUT", "HTG"), "payment_method_unavailable");
		assertThat(gateway.calls.get()).isZero();
	}

	@Test
	void withEveryPaymentMethodOff_noOrderIsTakenAndNothingIsHeld() throws Exception {
		createZone("500");
		settings(true, false, false, false);
		assertThat(offeredMethods()).isEmpty();
		assertThat(texts(quote(null, "HTG").get("paymentMethods"))).isEmpty();
		assertThat(texts(quote(locality, "HTG").get("paymentMethods"))).isEmpty();
		refused(pickupOrder(null, "HTG"), "payment_method_unavailable");
		refused(pickupOrder("PAY_LATER", "HTG"), "payment_method_unavailable");
		refused(pickupOrder("STRIPE_CHECKOUT", "USD"), "payment_method_unavailable");
		refused(deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500.00", "HTG"), "payment_method_unavailable");
	}

	@Test
	void deliveryOffLeavesPickupWorking() throws Exception {
		createZone("500");
		settings(false, true, true);
		var options = body(get("/api/v1/store/payment-options", null).andReturn());
		assertThat(options.get("fulfillment").get("pickup").asBoolean()).isTrue();
		assertThat(options.get("fulfillment").get("delivery").asBoolean()).isFalse();
		placedToPayLater(pickupOrder("PAY_LATER", "HTG"), "CASH_AT_PICKUP");
		refused(deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500.00", "HTG"), "delivery_unavailable");
	}

	@Test
	void pickupOffLeavesDeliveryWorking() throws Exception {
		createZone("500");
		var current = storeSettings.getPickup();
		storeSettings.savePickup(com.anadepot.testsupport.TestData.testPickup(false), current.version(), staff);
		var options = body(get("/api/v1/store/payment-options", null).andReturn());
		assertThat(options.get("fulfillment").get("pickup").asBoolean()).isFalse();
		assertThat(options.get("fulfillment").get("delivery").asBoolean()).isTrue();
		assertThat(offeredMethods()).contains("CASH_ON_DELIVERY", "STRIPE_CHECKOUT").doesNotContain("CASH_AT_PICKUP");
		placedToPayLater(deliveryOrder(freshPhone(), "CASH_ON_DELIVERY", "500.00", "HTG"), "CASH_ON_DELIVERY");
		int before = reserved();
		post("/api/v1/reservations", pickupOrder("PAY_LATER", "HTG"), null, key()).andExpect(status().is4xxClientError());
		assertThat(reserved()).isEqualTo(before);
	}

	@Test
	void repeatingASubmissionReturnsTheSameOrder_evenAfterTheMethodWasSwitchedOff() throws Exception {
		for (var method : List.of("PAY_LATER", "STRIPE_CHECKOUT")) {
			settings(true, true, true);
			var request = pickupOrder(method, "USD");
			var retryKey = key();
			int before = reserved();
			var first = body(post("/api/v1/reservations", request, null, retryKey).andExpect(status().is2xxSuccessful()).andReturn());
			settings(true, false, false, false);
			var again = body(post("/api/v1/reservations", request, null, retryKey).andExpect(status().is2xxSuccessful()).andReturn());
			assertThat(again.get("reference").asString()).isEqualTo(first.get("reference").asString());
			assertThat(reserved()).isEqualTo(before + 1);
		}
		assertThat(gateway.calls.get()).isZero();   // placing a card order does not open a payment either
	}
}
