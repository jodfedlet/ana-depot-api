package com.anadepot.infra.payment;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.core.payment.service.CheckoutGateway;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import com.github.tomakehurst.wiremock.WireMockServer;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The Stripe adapter over HTTP: the REAL Stripe SDK, configured by {@link StripeCheckoutGateway}, talks to a local WireMock double of the Stripe API
 * ({@code ana.stripe.api-base}). This proves what the adapter puts on the wire (authentication, idempotency key, form fields such as the disabled Adaptive
 * Pricing and the fixed return paths) and how it maps Stripe's answers and errors. No Stripe account is contacted. The business flow around it (reservation
 * state, webhook signature, ledger) is covered by the payment integration tests; a live Stripe test-mode round trip is e2e/storefront/stripe-real.mjs.
 */
class StripeCheckoutGatewayHttpTest {

	private static final String KEY = "sk_test_wiremock_only";
	private static final Instant NOW = Instant.parse("2026-12-08T12:00:00Z");

	private WireMockServer stripe;

	@BeforeEach
	void start() {
		stripe = new WireMockServer(wireMockConfig().dynamicPort().bindAddress("127.0.0.1"));
		stripe.start();
	}

	@AfterEach
	void stop() {
		stripe.stop();
	}

	private StripeCheckoutGateway gateway(List<String> currencies) {
		var props = new StripeProperties(true, KEY, "whsec_wiremock_only", currencies, "http://127.0.0.1:3100", 45, stripe.baseUrl());
		return new StripeCheckoutGateway(props, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private void accountIn(String country, String... supported) {
		stripe.stubFor(get(urlPathEqualTo("/v1/account")).willReturn(okJson("{\"id\":\"acct_test\",\"object\":\"account\",\"country\":\"" + country + "\"}")));
		var list = String.join(",", java.util.Arrays.stream(supported).map(c -> "\"" + c + "\"").toList());
		stripe.stubFor(get(urlPathEqualTo("/v1/country_specs/" + country))
				.willReturn(okJson("{\"id\":\"" + country + "\",\"object\":\"country_spec\",\"supported_payment_currencies\":[" + list + "]}")));
	}

	@Test
	void eligibilityIsTheIntersectionOfConfiguredAndCountrySupportedCurrenciesAndIsCached() {
		accountIn("US", "usd", "eur");
		var gw = gateway(List.of("HTG,USD"));

		assertThat(gw.eligibleCurrencies()).containsExactly(SupportedCurrency.USD);   // HTG is configured but not supported for a US account: never offered
		assertThat(gw.availability()).isEqualTo(CheckoutGateway.Availability.AVAILABLE);
		assertThat(gw.eligibleCurrencies()).containsExactly(SupportedCurrency.USD);

		// authenticated with the secret key only here, and asked once (the answer is cached for its positive lifetime)
		stripe.verify(1, getRequestedFor(urlPathEqualTo("/v1/account")).withHeader("Authorization", equalTo("Bearer " + KEY)));
		stripe.verify(1, getRequestedFor(urlPathEqualTo("/v1/country_specs/US")));
	}

	@Test
	void whenStripeCannotBeAskedNoCurrencyIsOfferedAndThePaymentIsTemporarilyUnavailable() {
		stripe.stubFor(get(urlPathEqualTo("/v1/account")).willReturn(aResponse().withStatus(500).withHeader("Content-Type", "application/json")
				.withBody("{\"error\":{\"type\":\"api_error\",\"message\":\"boom\"}}")));
		var gw = gateway(List.of("USD"));

		assertThat(gw.eligibleCurrencies()).isEmpty();                                // fail closed: no fallback currency
		assertThat(gw.availability()).isEqualTo(CheckoutGateway.Availability.TEMPORARILY_UNAVAILABLE);
	}

	@Test
	void aStripeThatDoesNotAnswerHoldsNoShopperForLong_andCardReturnsOnceItDoes() throws Exception {
		stripe.stubFor(get(urlPathEqualTo("/v1/account")).willReturn(okJson("{\"id\":\"acct_test\",\"object\":\"account\",\"country\":\"US\"}").withFixedDelay(6_000)));
		stripe.stubFor(get(urlPathEqualTo("/v1/country_specs/US"))
				.willReturn(okJson("{\"id\":\"US\",\"object\":\"country_spec\",\"supported_payment_currencies\":[\"usd\"]}")));
		var gw = gateway(List.of("USD"));

		var started = System.nanoTime();
		assertThat(gw.eligibleCurrencies()).isEmpty();
		assertThat(gw.availability()).isEqualTo(CheckoutGateway.Availability.TEMPORARILY_UNAVAILABLE);
		assertThat(gw.eligibleCurrencies()).isEmpty();
		// one wait for all of them, well within the browser's ten seconds
		assertThat(java.time.Duration.ofNanos(System.nanoTime() - started)).isLessThan(java.time.Duration.ofSeconds(5));

		for (int i = 0; i < 100 && gw.eligibleCurrencies().isEmpty(); i++) {
			Thread.sleep(100);
		}
		assertThat(gw.availability()).isEqualTo(CheckoutGateway.Availability.AVAILABLE);
		stripe.verify(1, getRequestedFor(urlPathEqualTo("/v1/account")));   // asked once, however many shoppers were waiting
	}

	@Test
	void createsAHostedCheckoutSessionWithTheExactAmountNoConversionAndAnIdempotencyKeyPerAttempt() {
		var attempt = UUID.randomUUID();
		stripe.stubFor(post(urlEqualTo("/v1/checkout/sessions")).willReturn(okJson(
				"{\"id\":\"cs_test_123\",\"object\":\"checkout.session\",\"url\":\"https://checkout.stripe.com/c/pay/cs_test_123\",\"expires_at\":" + NOW.plusSeconds(2700).getEpochSecond() + "}")));
		var gw = gateway(List.of("USD"));

		var session = gw.createSession(new CheckoutGateway.Request(attempt, "AD-7Q2X", Money.of("12.50", SupportedCurrency.USD), "fr", " client@example.test "));

		assertThat(session.sessionId()).isEqualTo("cs_test_123");
		assertThat(session.url()).isEqualTo("https://checkout.stripe.com/c/pay/cs_test_123");
		assertThat(session.expiresAt()).isEqualTo(NOW.plusSeconds(2700));

		stripe.verify(postRequestedFor(urlEqualTo("/v1/checkout/sessions"))
				.withHeader("Authorization", equalTo("Bearer " + KEY))
				.withHeader("Idempotency-Key", equalTo("ana-attempt-" + attempt)));
		var form = URLDecoder.decode(stripe.getAllServeEvents().getFirst().getRequest().getBodyAsString(), StandardCharsets.UTF_8);
		assertThat(form)
				.contains("mode=payment")
				.contains("adaptive_pricing[enabled]=false")                            // Stripe must not convert into the customer's currency
				.contains("line_items[0][price_data][currency]=usd")
				.contains("line_items[0][price_data][unit_amount]=1250")                // minor units, exactly the reservation's amount
				.contains("success_url=http://127.0.0.1:3100/payment/return?reference=AD-7Q2X&attempt=" + attempt + "&lang=fr")
				.contains("cancel_url=http://127.0.0.1:3100/payment/cancelled?reference=AD-7Q2X&lang=fr")
				.contains("client_reference_id=" + attempt)
				.contains("metadata[attempt_id]=" + attempt)
				.contains("expires_at=" + NOW.plusSeconds(45 * 60).getEpochSecond())
				.contains("locale=fr")
				.contains("customer_email=client@example.test");
	}

	@Test
	void aCreolePageIsLabelledInCreoleAndLeavesTheCheckoutLanguageToStripe() {
		stripe.stubFor(post(urlEqualTo("/v1/checkout/sessions")).willReturn(okJson(
				"{\"id\":\"cs_test_ht\",\"object\":\"checkout.session\",\"url\":\"https://checkout.stripe.com/c/pay/cs_test_ht\"}")));
		var attempt = UUID.randomUUID();
		var session = gateway(List.of("HTG")).createSession(new CheckoutGateway.Request(attempt, "AD-HT01", Money.of("1500.00", SupportedCurrency.HTG), "ht", null));

		assertThat(session.expiresAt()).isEqualTo(NOW.plusSeconds(45 * 60));      // Stripe gave no expiry: the requested one is kept
		var form = URLDecoder.decode(stripe.getAllServeEvents().getFirst().getRequest().getBodyAsString(), StandardCharsets.UTF_8);
		assertThat(form).contains("line_items[0][price_data][currency]=htg").contains("line_items[0][price_data][unit_amount]=150000")
				.contains("success_url=http://127.0.0.1:3100/payment/return?reference=AD-HT01").contains("Kòmand AD-HT01")
				.doesNotContain("locale=").doesNotContain("customer_email");
	}

	@Test
	void stripeRefusalsAreMappedToStableErrorCodesWithoutLeakingStripeObjects() {
		var gw = gateway(List.of("USD"));
		var request = new CheckoutGateway.Request(UUID.randomUUID(), "AD-ERR1", Money.of("0.10", SupportedCurrency.USD), "fr", null);

		refuseWith("amount_too_small");
		assertThatThrownBy(() -> gw.createSession(request)).isInstanceOfSatisfying(DomainRuleViolation.class, e -> assertThat(e.code()).isEqualTo("amount_below_minimum"));
		refuseWith("currency_not_supported");
		assertThatThrownBy(() -> gw.createSession(request)).isInstanceOfSatisfying(DomainRuleViolation.class, e -> assertThat(e.code()).isEqualTo("currency_not_available_online"));
		refuseWith("parameter_invalid_integer");
		assertThatThrownBy(() -> gw.createSession(request)).isInstanceOfSatisfying(DomainRuleViolation.class, e -> assertThat(e.code()).isEqualTo("payment_provider_error"));
	}

	@Test
	void aSessionWithoutAPaymentPageIsRefused() {
		stripe.stubFor(post(urlEqualTo("/v1/checkout/sessions")).willReturn(okJson("{\"id\":\"cs_test_nourl\",\"object\":\"checkout.session\"}")));
		var request = new CheckoutGateway.Request(UUID.randomUUID(), "AD-NOURL", Money.of("5.00", SupportedCurrency.USD), "fr", null);

		assertThatThrownBy(() -> gateway(List.of("USD")).createSession(request))
				.isInstanceOfSatisfying(DomainRuleViolation.class, e -> assertThat(e.code()).isEqualTo("payment_provider_error"));
	}

	@Test
	void disabledStripeNeverCallsTheNetwork() {
		var gw = new StripeCheckoutGateway(new StripeProperties(false, null, null, List.of(), null, 30, stripe.baseUrl()), Clock.fixed(NOW, ZoneOffset.UTC));

		assertThat(gw.enabled()).isFalse();
		assertThat(gw.eligibleCurrencies()).isEqualTo(Set.of());
		assertThatThrownBy(() -> gw.createSession(new CheckoutGateway.Request(UUID.randomUUID(), "AD-OFF", Money.of("5.00", SupportedCurrency.USD), "fr", null)))
				.isInstanceOfSatisfying(DomainRuleViolation.class, e -> assertThat(e.code()).isEqualTo("online_payment_unavailable"));
		assertThat(stripe.getAllServeEvents()).isEmpty();
	}

	private void refuseWith(String code) {
		stripe.resetAll();
		stripe.stubFor(post(urlEqualTo("/v1/checkout/sessions")).willReturn(aResponse().withStatus(400).withHeader("Content-Type", "application/json")
				.withBody("{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"" + code + "\",\"message\":\"refused\"}}")));
	}
}
