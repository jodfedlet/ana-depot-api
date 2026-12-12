package com.anadepot.infra.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * SEC-001 regression: before the fix a signed-in account had no unit or pending-order cap, and a guest's five-unit cap applied per request only,
 * so one account (or one phone, across orders) could hold the whole stock of a product in orders nobody reviews. Strict limits are set here so the
 * test stays small; production defaults are documented in application.yaml.
 */
@TestPropertySource(properties = { "ana.reservation.customer-max-units=3", "ana.reservation.customer-max-pending=2", "ana.reservation.max-units-per-order=8" })
class ReservationHoldLimitsIntegrationTest extends ReservationHttpSupport {

	@BeforeEach
	void pickup() {
		ensurePickupAvailable();
	}

	private int reserved(com.anadepot.core.catalog.model.Product p) {
		return inventory.positionsOf(List.of(p.id())).get(p.id()).getFirst().reserved();
	}

	@Test
	void anAccountCannotReserveMoreThanItsPerProductCapInOneOrder() throws Exception {
		var mattress = stockedMattress(50);
		post("/api/v1/reservations", request(freshPhone(), line(mattress, 4, "HTG")), token(UUID.randomUUID()), key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("customer_quantity_limit"));
		assertThat(reserved(mattress)).isZero();
	}

	@Test
	void anAccountCannotSplitTheSameProductAcrossLinesOrOrdersToPassItsCap() throws Exception {
		var mattress = stockedMattress(50);
		var bearer = token(UUID.randomUUID());
		post("/api/v1/reservations", request(freshPhone(), line(mattress, 2, "HTG"), line(mattress, 2, "HTG")), bearer, key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("customer_quantity_limit"));
		reserve(request(freshPhone(), line(mattress, 2, "HTG")), bearer);
		post("/api/v1/reservations", request(freshPhone(), line(mattress, 2, "HTG")), bearer, key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("customer_quantity_limit"));
		reserve(request(freshPhone(), line(mattress, 1, "HTG")), bearer);   // 2 + 1 = the cap exactly
		assertThat(reserved(mattress)).isEqualTo(3);
	}

	@Test
	void anAccountCannotStackMorePendingOrdersThanItsCap() throws Exception {
		var mattress = stockedMattress(50);
		var bearer = token(UUID.randomUUID());
		var phone = freshPhone();
		reserve(request(phone, line(mattress, 1, "HTG")), bearer);
		reserve(request(phone, line(mattress, 1, "HTG")), bearer);
		post("/api/v1/reservations", request(phone, line(mattress, 1, "HTG")), bearer, key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("customer_pending_limit"));
		// another account is not affected
		reserve(request(freshPhone(), line(mattress, 1, "HTG")), token(UUID.randomUUID()));
		assertThat(reserved(mattress)).isEqualTo(3);
	}

	@Test
	void concurrentSubmissionsFromOneAccountCannotRaceThePendingCap() throws Exception {
		var mattress = stockedMattress(50);
		var bearer = token(UUID.randomUUID());
		var pool = Executors.newFixedThreadPool(6);
		var start = new CountDownLatch(1);
		var calls = new ArrayList<Callable<Integer>>();
		for (int i = 0; i < 6; i++) {
			calls.add(() -> {
				start.await();
				return post("/api/v1/reservations", request(freshPhone(), line(mattress, 1, "HTG")), bearer, key()).andReturn().getResponse().getStatus();
			});
		}
		var futures = calls.stream().map(pool::submit).toList();
		start.countDown();
		var created = 0;
		for (var f : futures) {
			if (f.get(60, TimeUnit.SECONDS) == 201) {
				created++;
			}
		}
		pool.shutdown();
		assertThat(created).isEqualTo(2);
		assertThat(reserved(mattress)).isEqualTo(2);
	}

	@Test
	void aGuestPhoneCannotPassTheFiveUnitCapAcrossOrders() throws Exception {
		var mattress = stockedMattress(50);
		var phone = freshPhone();
		reserve(request(phone, line(mattress, 3, "HTG")), null);
		post("/api/v1/reservations", request(phone, line(mattress, 3, "HTG")), null, key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("guest_quantity_limit"));
		post("/api/v1/reservations", request(phone.substring(0, 4) + " " + phone.substring(4), line(mattress, 3, "HTG")), null, key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("guest_quantity_limit"));   // the same number, formatted differently
		reserve(request(phone, line(mattress, 2, "HTG")), null);
		assertThat(reserved(mattress)).isEqualTo(5);
	}

	@Test
	void noOrderMayExceedTheTotalUnitCapWhateverItsAuthor() throws Exception {
		var a = stockedMattress(50);
		var b = stockedMattress(50);
		var c = stockedMattress(50);
		post("/api/v1/reservations", request(freshPhone(), line(a, 3, "HTG"), line(b, 3, "HTG"), line(c, 3, "HTG")), token(UUID.randomUUID()), key())
				.andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("order_quantity_limit"));
		assertThat(reserved(a) + reserved(b) + reserved(c)).isZero();
	}
}
