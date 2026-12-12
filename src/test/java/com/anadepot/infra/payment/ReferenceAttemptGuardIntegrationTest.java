package com.anadepot.infra.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.core.shared.money.SupportedCurrency;
import com.anadepot.infra.reservation.ReservationHttpSupport;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * SEC-003 / SEC-005 regression: every guest endpoint that accepts "order reference + phone number" shares ONE per-reference failed-attempt window, for
 * anonymous AND signed-in callers, whatever their address. Before the fix only lookup / cancel / payment-method counted, only for anonymous callers, and the
 * five payment endpoints did not count at all, so the reference's phone number could be guessed without limit. The card provider is the FAKE of
 * {@link OnlinePaymentIntegrationTest} (switched on so checkout reaches its ownership check): this proves nothing about real Stripe.
 */
@Import(OnlinePaymentIntegrationTest.Fake.class)
@TestPropertySource(properties = { "ana.rate-limit.limits[reservation.lookup.reference].max-requests=3",
		"ana.rate-limit.limits[reservation.lookup.reference].window=PT10M" })
class ReferenceAttemptGuardIntegrationTest extends ReservationHttpSupport {

	private static final AtomicInteger NEXT = new AtomicInteger(1);

	@Autowired OnlinePaymentIntegrationTest.FakeGateway gateway;

	@BeforeEach
	void pickup() {
		ensurePickupAvailable();
		gateway.enabled = true;
		gateway.providerDown = false;
		gateway.eligible = Set.of(SupportedCurrency.USD, SupportedCurrency.HTG);
	}

	/** A distinct client address per call: rotating addresses must not reset the window. */
	private static String ip() {
		int n = NEXT.getAndIncrement();
		return "203.0." + (n / 250 + 1) + "." + (n % 250 + 1);
	}

	private enum Endpoint {
		LOOKUP, CANCEL, PAYMENT_METHOD, CHECKOUT, ONLINE_STATUS, MANUAL_STATUS, RECEIPT, RECEIPT_CONTENT
	}

	private AbstractMockHttpServletRequestBuilder<?> request(Endpoint e, String ref, String phone) {
		var base = "/api/v1/reservations/" + ref;
		return switch (e) {
			case LOOKUP -> jsonPost("/api/v1/reservations/lookup", body("reference", ref, "phone", phone));
			case CANCEL -> jsonPost("/api/v1/reservations/cancel", body("reference", ref, "phone", phone, "reason", "test"));
			case PAYMENT_METHOD -> jsonPost(base + "/payment-method", body("phone", phone, "method", "CASH_AT_PICKUP"));
			case CHECKOUT -> jsonPost(base + "/payments/checkout-session", body("phone", phone, "currency", "HTG")).header("Idempotency-Key", key());
			case ONLINE_STATUS -> jsonPost(base + "/payments/status", body("phone", phone));
			case MANUAL_STATUS -> jsonPost(base + "/manual-payment/status", body("phone", phone));
			case RECEIPT -> MockMvcRequestBuilders.multipart(base + "/manual-payment/receipt").file(new MockMultipartFile("file", "r.jpg", "image/jpeg", new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF }))
					.param("phone", phone == null ? "" : phone).header("Idempotency-Key", key());
			case RECEIPT_CONTENT -> jsonPost(base + "/manual-payment/receipts/" + UUID.randomUUID() + "/content", body("phone", phone));
		};
	}

	private static MockHttpServletRequestBuilder jsonPost(String path, Map<String, Object> body) {
		return MockMvcRequestBuilders.post(path).contentType("application/json").content(json(new LinkedHashMap<>(body)));
	}

	/** Like {@link Map#of} but a null phone (a signed-in owner sending none) is allowed. */
	private static Map<String, Object> body(Object... kv) {
		var m = new HashMap<String, Object>();
		for (int i = 0; i < kv.length; i += 2) {
			m.put((String) kv[i], kv[i + 1]);
		}
		return m;
	}

	private ResultActions call(Endpoint e, String ref, String phone, String bearer) throws Exception {
		var req = request(e, ref, phone).with(r -> {
			r.setRemoteAddr(ip());
			return r;
		});
		if (bearer != null) {
			req.header("Authorization", "Bearer " + bearer);
		}
		return mvc.perform(req);
	}

	private String guestOrder(String phone) {
		return submit(key(), line(stockedMattress(5), 1, SupportedCurrency.HTG), phone).reference();
	}

	private static String wrongPhone(int i) {
		return "3999000" + i;
	}

	@Test
	void everyGuestEndpointCountsAnonymousFailuresFromRotatingAddressesAgainstTheSameReference() throws Exception {
		for (var endpoint : Endpoint.values()) {
			var phone = freshPhone();
			var ref = guestOrder(phone);
			for (int i = 0; i < 3; i++) {
				call(endpoint, ref, wrongPhone(i), null).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("reservation_not_found"));
			}
			// locked: on this endpoint and on every other one, even with the right phone
			call(endpoint, ref, phone, null).andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
			call(Endpoint.LOOKUP, ref, phone, null).andExpect(status().isTooManyRequests());
		}
	}

	@Test
	void aSignedInNonOwnerIsCountedAndThenRefusedLikeAGuest() throws Exception {
		for (var endpoint : Endpoint.values()) {
			var phone = freshPhone();
			var ref = guestOrder(phone);
			for (int i = 0; i < 3; i++) {
				call(endpoint, ref, wrongPhone(i), token(UUID.randomUUID())).andExpect(status().isNotFound());   // a new account every time
			}
			call(Endpoint.LOOKUP, ref, phone, null).andExpect(status().isTooManyRequests());
			// a signed-in stranger holding the RIGHT phone gets nothing while locked
			var locked = call(endpoint, ref, phone, token(UUID.randomUUID())).andReturn().getResponse().getStatus();
			assertThat(locked).as(endpoint.name()).isEqualTo(429);
		}
	}

	@Test
	void failuresOnDifferentEndpointsShareOneWindow() throws Exception {
		var phone = freshPhone();
		var ref = guestOrder(phone);
		call(Endpoint.ONLINE_STATUS, ref, wrongPhone(1), null).andExpect(status().isNotFound());
		call(Endpoint.MANUAL_STATUS, ref, wrongPhone(2), token(UUID.randomUUID())).andExpect(status().isNotFound());
		call(Endpoint.RECEIPT_CONTENT, ref, wrongPhone(3), null).andExpect(status().isNotFound());
		call(Endpoint.LOOKUP, ref, phone, null).andExpect(status().isTooManyRequests());
	}

	@Test
	void successfulProofsNeverCount() throws Exception {
		var phone = freshPhone();
		var ref = guestOrder(phone);
		for (int i = 0; i < 6; i++) {
			call(Endpoint.LOOKUP, ref, phone, null).andExpect(status().isOk());
			call(Endpoint.ONLINE_STATUS, ref, phone, null).andExpect(status().isOk());
		}
		call(Endpoint.LOOKUP, ref, phone, null).andExpect(status().isOk());
	}

	@Test
	void theSignedInOwnerStillReachesTheirOrderWhileStrangersHaveLockedItsReference() throws Exception {
		var owner = UUID.randomUUID();
		var phone = freshPhone();
		var ref = reserve(request(phone, line(stockedMattress(5), 1, "HTG")), token(owner)).get("reference").asString();
		for (int i = 0; i < 3; i++) {
			call(Endpoint.ONLINE_STATUS, ref, wrongPhone(i), null).andExpect(status().isNotFound());
		}
		call(Endpoint.LOOKUP, ref, phone, null).andExpect(status().isTooManyRequests());
		call(Endpoint.ONLINE_STATUS, ref, wrongPhone(9), token(owner)).andExpect(status().isOk());   // the account proves ownership; the phone is ignored while locked
		call(Endpoint.MANUAL_STATUS, ref, null, token(owner)).andExpect(status().isOk());
	}

	@Test
	void aMalformedReferenceIsTheSameNotFoundAndCreatesNoWindow() throws Exception {
		for (var endpoint : List.of(Endpoint.ONLINE_STATUS, Endpoint.MANUAL_STATUS, Endpoint.CHECKOUT)) {
			call(endpoint, "NOT-A-REFERENCE", wrongPhone(1), null).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("reservation_not_found"));
		}
	}

	// SEC-015: the multipart receipt upload reads its phone from the form only; a query-string phone is refused before anything else happens.
	@Test
	void theReceiptUploadRefusesAPhoneInTheQueryString() throws Exception {
		var phone = freshPhone();
		var ref = guestOrder(phone);
		mvc.perform(MockMvcRequestBuilders.multipart("/api/v1/reservations/" + ref + "/manual-payment/receipt?phone=" + phone)
				.file(new MockMultipartFile("file", "r.jpg", "image/jpeg", new byte[] { (byte) 0xFF, (byte) 0xD8, (byte) 0xFF })).header("Idempotency-Key", key()))
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("validation_failed")).andExpect(jsonPath("$.errors[0].code").value("not_allowed_in_query"));
	}
}
