package com.anadepot.infra.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.infra.reservation.ReservationHttpSupport;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The default test context has NO private receipts bucket: nothing that needs a receipt may be offered, and the existing reservation-only flow is untouched. */
class ManualPaymentWithoutReceiptStorageIntegrationTest extends ReservationHttpSupport {

	String owner;

	@BeforeEach
	void setUp() {
		ensurePickupAvailable();
		owner = newStaffToken();
	}

	@Test
	void aMethodCannotBeEnabledWhileReceiptsCannotBeStored_andNothingIsOffered() throws Exception {
		var current = body(get("/api/v1/admin/settings/payment-methods", owner).andExpect(status().isOk()).andReturn());
		assertThat(current.get("receiptStorageConfigured").asBoolean()).isFalse();
		long version = current.get("methods").get(0).get("version").asLong();
		var request = new LinkedHashMap<String, Object>(Map.of("phone", "+509 3712 3456", "enabled", true, "version", version));
		put("/api/v1/admin/settings/payment-methods/MONCASH", request, owner).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("receipt_storage_not_configured"));
		// a number can still be prepared (disabled) and then enabled once storage exists
		request.put("enabled", false);
		put("/api/v1/admin/settings/payment-methods/MONCASH", request, owner).andExpect(status().isOk()).andExpect(jsonPath("$.available").value(false)).andExpect(jsonPath("$.phone").value("+50937123456"));
		var options = body(get("/api/v1/store/payment-options", null).andExpect(status().isOk()).andReturn());
		assertThat(options.get("manualMethods")).isEmpty();
	}

	@Test
	void reservationOnlyCheckoutIsUnchanged_andChoosingAMethodIsRefused() throws Exception {
		var mattress = stockedMattress(10);
		var plain = reserve(request(freshPhone(), line(mattress, 1, "HTG")), null);
		assertThat(plain.get("status").asString()).isEqualTo("PENDING_REVIEW");
		assertThat(plain.get("manualPayment").isNull()).isTrue();
		var chosen = request(freshPhone(), line(mattress, 1, "HTG"));
		chosen.put("paymentMethod", "MONCASH");
		post("/api/v1/reservations", chosen, null, key()).andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("payment_method_unavailable"));
	}

	@Test
	void theLedgerNeverTakesMonCashOrNatCashFromTheCounterEndpointOrReversesThem() throws Exception {
		var mattress = stockedMattress(10);
		var r = submit(key(), line(mattress, 1, com.anadepot.core.shared.money.SupportedCurrency.HTG));
		ready(r);
		for (var method : new String[] { "MONCASH", "NATCASH", "STRIPE_CHECKOUT" }) {
			post("/api/v1/admin/reservations/" + r.id() + "/payments", Map.of("amount", "25000.00", "currency", "HTG", "method", method), owner, key())
					.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("method_not_allowed"));
		}
		assertThat(payments.reconcile(r.id()).consistent()).isTrue();
	}
}
