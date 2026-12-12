package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.PaymentAttempt;
import com.anadepot.core.payment.service.OnlinePaymentService;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.reservation.model.Balance;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.money.SupportedCurrency;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer side of online payment (docs/payments-stripe.md). Nothing here decides that money arrived: {@code status} reads the database, which only a
 * verified provider webhook changes. The amount to pay is never accepted from the client.
 */
@RestController
class OnlinePaymentController {

	private final OnlinePaymentService online;
	private final com.anadepot.infra.ratelimit.ReferenceAttemptGuard referenceGuard;
	private final com.anadepot.core.settings.service.StoreSettingsService settings;
	private final com.anadepot.core.payment.service.PaymentMethodSettingsService manualMethods;

	private final com.anadepot.core.delivery.service.DeliveryService deliveries;
	private final com.anadepot.core.payment.service.CheckoutPaymentRules rules;

	OnlinePaymentController(OnlinePaymentService online, com.anadepot.infra.ratelimit.ReferenceAttemptGuard referenceGuard, com.anadepot.core.settings.service.StoreSettingsService settings, com.anadepot.core.payment.service.PaymentMethodSettingsService manualMethods,
			com.anadepot.core.delivery.service.DeliveryService deliveries, com.anadepot.core.payment.service.CheckoutPaymentRules rules) {
		this.deliveries = deliveries;
		this.rules = rules;
		this.online = online;
		this.referenceGuard = referenceGuard;
		this.settings = settings;
		this.manualMethods = manualMethods;
	}

	/**
	 * What payment options exist RIGHT NOW, decided by the backend (never by frontend configuration). {@code online}: the hosted card option, present only when AVAILABLE (kept for older
	 * clients). {@code onlineStatus}: AVAILABLE | DISABLED (switched off, or the account cannot charge any configured currency) | TEMPORARILY_UNAVAILABLE (switched on, provider not reachable).
	 * {@code atPickup.available}: pickup orders are open. {@code summary}: BOTH | PICKUP_ONLY | NONE (NONE = no order can be placed, so nothing can be paid); kept for older clients, which should
	 * read {@code methods}: every method a customer can CHOOSE at checkout right now, with the ways of receiving the order and the currencies it applies to. {@code fulfillment}: which ways of
	 * receiving an order are open.
	 */
	record Options(OnlineOption online, String onlineStatus, AtPickup atPickup, String summary, List<String> manualMethods, List<Method> methods, Fulfillment fulfillment) {
	}

	record Method(String method, List<String> fulfillments, List<String> currencies) {
	}

	record Fulfillment(boolean pickup, boolean delivery) {
	}

	record AtPickup(boolean available) {
	}

	record OnlineOption(String provider, List<String> currencies) {
	}

	record CheckoutRequest(String currency, String phone) {
	}

	record StatusRequest(String phone) {
	}

	record CheckoutResponse(UUID attemptId, String checkoutUrl, String currency, String amount, Instant expiresAt, boolean reused) {
	}

	record AttemptView(UUID id, String currency, String amount, String status, Instant createdAt, Instant settledAt) {
		static AttemptView of(PaymentAttempt a) {
			return new AttemptView(a.id(), a.amount().currency().name(), a.amount().amount().toPlainString(), a.status().name(), a.createdAt(),
					a.status() == com.anadepot.core.payment.model.AttemptStatus.SUCCEEDED ? a.updatedAt() : null);
		}
	}

	record BalanceView(String currency, String total, String paid, String due) {
		static BalanceView of(Balance b) {
			return new BalanceView(b.total().currency().name(), b.total().amount().toPlainString(), b.paid().amount().toPlainString(), b.due().amount().toPlainString());
		}
	}

	record ReservationState(String reference, String status, String paymentStatus, List<BalanceView> balances) {
	}

	record StatusResponse(ReservationState reservation, List<AttemptView> attempts) {
	}

	@GetMapping("/api/v1/store/payment-options")
	Options options() {
		var availability = online.availability();
		var currencies = availability == com.anadepot.core.payment.service.CheckoutGateway.Availability.AVAILABLE ? online.availableCurrencies().stream().map(Enum::name).sorted().toList() : List.<String>of();
		var pickup = settings.getPickup().availability() == com.anadepot.core.settings.model.PickupSettings.Availability.AVAILABLE;
		var delivery = deliveries.open();
		var summary = !pickup && !delivery ? "NONE" : currencies.isEmpty() ? "PICKUP_ONLY" : "BOTH";
		// MonCash / NatCash the customer may CHOOSE at checkout right now (enabled, valid number, receipts can be stored). Names only: the recipient number is never published here.
		var manual = pickup || delivery ? manualMethods.availableMethods().stream().map(Enum::name).sorted().toList() : List.<String>of();
		return new Options(currencies.isEmpty() ? null : new OnlineOption("STRIPE", currencies), availability.name(), new AtPickup(pickup), summary, manual, methods(pickup, delivery),
				new Fulfillment(pickup, delivery));
	}

	private List<Method> methods(boolean pickup, boolean delivery) {
		var open = new java.util.ArrayList<com.anadepot.core.reservation.model.FulfillmentMethod>();
		if (pickup) {
			open.add(com.anadepot.core.reservation.model.FulfillmentMethod.PICKUP);
		}
		if (delivery) {
			open.add(com.anadepot.core.reservation.model.FulfillmentMethod.DELIVERY);
		}
		var byMethod = new java.util.EnumMap<com.anadepot.core.payment.model.PaymentMethod, java.util.Set<String>[]>(com.anadepot.core.payment.model.PaymentMethod.class);
		for (var fulfillment : open) {
			for (var currency : SupportedCurrency.values()) {
				for (var method : rules.offered(fulfillment, currency)) {
					@SuppressWarnings("unchecked")
					var sets = byMethod.computeIfAbsent(method, m -> new java.util.Set[] { new java.util.TreeSet<String>(), new java.util.TreeSet<String>() });
					sets[0].add(fulfillment.name());
					sets[1].add(currency.name());
				}
			}
		}
		return byMethod.entrySet().stream().map(e -> new Method(e.getKey().name(), List.copyOf(e.getValue()[0]), List.copyOf(e.getValue()[1]))).toList();
	}

	@PostMapping("/api/v1/reservations/{reference}/payments/checkout-session")
	ResponseEntity<CheckoutResponse> checkout(@PathVariable String reference, @RequestHeader(value = "Idempotency-Key", required = false) String key,
			@RequestBody CheckoutRequest body, Authentication authentication) {
		if (body == null || body.currency() == null || body.currency().isBlank()) {
			throw new FieldValidationException(List.of(new FieldIssue("currency", "required")));
		}
		SupportedCurrency currency;
		try {
			currency = SupportedCurrency.parse(body.currency().strip());
		} catch (DomainRuleViolation e) {
			throw new FieldValidationException(List.of(new FieldIssue("currency", "invalid")));
		}
		var result = guarded(access(reference, body.phone(), authentication), a -> online.createCheckout(a, currency, key));
		var a = result.attempt();
		return ResponseEntity.status(result.reused() ? HttpStatus.OK : HttpStatus.CREATED)
				.body(new CheckoutResponse(a.id(), a.checkoutUrl(), a.amount().currency().name(), a.amount().amount().toPlainString(), a.expiresAt(), result.reused()));
	}

	@PostMapping("/api/v1/reservations/{reference}/payments/status")
	StatusResponse status(@PathVariable String reference, @RequestBody(required = false) StatusRequest body, Authentication authentication) {
		var status = guarded(access(reference, body == null ? null : body.phone(), authentication), online::status);
		var r = status.reservation();
		var attempts = status.attempts().stream().map(AttemptView::of).toList();
		return new StatusResponse(new ReservationState(r.reference(), r.status().name(), r.paymentStatus().name(), r.balances().values().stream().map(BalanceView::of).toList()), attempts);
	}

	/** SEC-003 / SEC-005: every phone proof on this endpoint goes through the shared per-reference failed-attempt throttle. */
	private <T> T guarded(ReservationAccess access, java.util.function.Function<ReservationAccess, T> action) {
		return referenceGuard.attempt(access.reference(), access.userId(), access.phone(), phone -> action.apply(new ReservationAccess(access.reference(), phone, access.userId())));
	}

	private static ReservationAccess access(String reference, String phone, Authentication authentication) {
		UUID userId = null;
		if (authentication != null && !(authentication instanceof AnonymousAuthenticationToken) && authentication.isAuthenticated()) {
			userId = UUID.fromString(authentication.getName());
		}
		if (userId == null && (phone == null || phone.isBlank())) {
			throw new FieldValidationException(List.of(new FieldIssue("phone", "required")));
		}
		return new ReservationAccess(reference, phone, userId);
	}
}
