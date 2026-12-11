package com.anadepot.infra.payment;

import com.anadepot.core.payment.service.CheckoutGateway;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import com.stripe.StripeClient;
import com.stripe.exception.StripeException;
import com.stripe.net.RequestOptions;
import com.stripe.param.checkout.SessionCreateParams;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Stripe Checkout (hosted page) behind {@link CheckoutGateway}. Stripe objects never leave this class. The secret key is used only here.
 * Eligibility is asked of Stripe for the connected account (its country's supported payment currencies) AND restricted to the configured list;
 * if Stripe cannot be asked, no currency is offered (fail closed). There is no fallback currency and no conversion.
 * A shopper never waits for a slow Stripe: the question is asked once, on its own thread, and a request waits for it a few seconds at most.
 * Card payment is then offered once Stripe has answered, and the other payment methods are not held up.
 */
@Component
class StripeCheckoutGateway implements CheckoutGateway {

	private static final Logger log = LoggerFactory.getLogger(StripeCheckoutGateway.class);
	private static final Duration POSITIVE_CACHE = Duration.ofMinutes(10);
	private static final Duration NEGATIVE_CACHE = Duration.ofMinutes(1);
	/** Counted from the moment Stripe was asked, and well under the browser's request timeout. */
	private static final Duration LOOKUP_PATIENCE = Duration.ofSeconds(3);

	private final StripeProperties config;
	private final Clock clock;
	private final StripeClient client;
	private final Set<SupportedCurrency> configured;
	private final AtomicReference<Cached> eligibility = new AtomicReference<>();
	private Lookup lookup;   // guarded by this

	private record Cached(Set<SupportedCurrency> currencies, Instant until, boolean failed) {
	}

	private record Lookup(CompletableFuture<Set<SupportedCurrency>> answer, long patienceEndsAt) {
	}

	StripeCheckoutGateway(StripeProperties properties, Clock clock) {
		this.config = properties;
		this.clock = clock;
		this.configured = parseCurrencies(config.enabledCurrencies());
		if (!config.enabled()) {
			this.client = null;
			return;
		}
		var problems = problems(config, configured);
		if (!problems.isEmpty()) {
			throw new IllegalStateException("Stripe is enabled but not configured correctly: " + String.join("; ", problems));
		}
		var builder = StripeClient.builder().setApiKey(config.secretKey().strip()).setConnectTimeout(5_000).setReadTimeout(15_000).setMaxNetworkRetries(2);
		if (config.apiBase() != null && !config.apiBase().isBlank()) {
			builder.setApiBase(config.apiBase().strip());
		}
		this.client = builder.build();
	}

	static Set<SupportedCurrency> parseCurrencies(java.util.List<String> raw) {
		var result = EnumSet.noneOf(SupportedCurrency.class);
		if (raw != null) {
			for (var item : raw) {
				Arrays.stream(item.split(",")).map(String::strip).filter(c -> !c.isEmpty()).forEach(c -> result.add(SupportedCurrency.parse(c)));
			}
		}
		return result;
	}

	static java.util.List<String> problems(StripeProperties config, Set<SupportedCurrency> currencies) {
		var problems = new java.util.ArrayList<String>();
		if (config.secretKey() == null || config.secretKey().isBlank()) {
			problems.add("STRIPE_SECRET_KEY is not set");
		}
		if (config.webhookSecret() == null || config.webhookSecret().isBlank()) {
			problems.add("STRIPE_WEBHOOK_SECRET is not set");
		}
		if (currencies.isEmpty()) {
			problems.add("ANA_STRIPE_ENABLED_CURRENCIES is empty");
		}
		if (!validReturnBase(config.returnBaseUrl())) {
			problems.add("ANA_STRIPE_RETURN_BASE_URL must be an https origin (http only for localhost)");
		}
		if (config.checkoutExpirationMinutes() < 30 || config.checkoutExpirationMinutes() > 1440) {
			problems.add("ANA_STRIPE_CHECKOUT_EXPIRATION_MINUTES must be between 30 and 1440");
		}
		return problems;
	}

	/** An origin only (no path, query, credentials); https, or http for loopback development. */
	static boolean validReturnBase(String value) {
		if (value == null || value.isBlank()) {
			return false;
		}
		try {
			var u = URI.create(value.strip());
			var loopback = "localhost".equals(u.getHost()) || "127.0.0.1".equals(u.getHost());
			var schemeOk = "https".equals(u.getScheme()) || ("http".equals(u.getScheme()) && loopback);
			var originOnly = u.getRawUserInfo() == null && (u.getRawPath() == null || u.getRawPath().isEmpty()) && u.getRawQuery() == null && u.getRawFragment() == null;
			return schemeOk && originOnly && u.getHost() != null;
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	@Override
	public boolean enabled() {
		return client != null;
	}

	@Override
	public Availability availability() {
		if (client == null) {
			return Availability.DISABLED;
		}
		var offered = eligibleCurrencies();   // fills (or reuses) the cache, including the failure flag
		var cached = eligibility.get();
		if (!offered.isEmpty()) {
			return Availability.AVAILABLE;
		}
		return cached == null || cached.failed() ? Availability.TEMPORARILY_UNAVAILABLE : Availability.DISABLED;
	}

	@Override
	public Set<SupportedCurrency> eligibleCurrencies() {
		if (client == null) {
			return Set.of();
		}
		var cached = eligibility.get();
		if (cached != null && cached.until().isAfter(clock.instant())) {
			return cached.currencies();
		}
		var pending = pendingLookup();
		try {
			return pending.answer().get(Math.max(0, pending.patienceEndsAt() - System.nanoTime()), TimeUnit.NANOSECONDS);
		} catch (TimeoutException e) {
			// still waiting for Stripe: the last answer it gave stands, otherwise no card for now
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		} catch (ExecutionException e) {
			log.warn("Stripe: currency eligibility check failed ({})", e.getCause().getClass().getSimpleName());
		}
		return cached == null ? Set.of() : cached.currencies();
	}

	/** The question already on its way to Stripe, or a new one. */
	private synchronized Lookup pendingLookup() {
		if (lookup == null || lookup.answer().isDone()) {
			var answer = CompletableFuture.supplyAsync(this::askStripe, task -> Thread.ofVirtual().name("stripe-eligibility").start(task));
			lookup = new Lookup(answer, System.nanoTime() + LOOKUP_PATIENCE.toNanos());
		}
		return lookup;
	}

	private Set<SupportedCurrency> askStripe() {
		Set<SupportedCurrency> result;
		try {
			var account = client.v1().accounts().retrieveCurrent();
			var spec = client.v1().countrySpecs().retrieve(account.getCountry());
			var supported = spec.getSupportedPaymentCurrencies().stream().map(c -> c.toUpperCase(Locale.ROOT)).collect(java.util.stream.Collectors.toSet());
			result = EnumSet.noneOf(SupportedCurrency.class);
			for (var c : configured) {
				if (supported.contains(c.name())) {
					result.add(c);
				} else {
					log.warn("Stripe: {} is configured but not supported for the connected account's country; online payment stays off for it", c);
				}
			}
			eligibility.set(new Cached(Set.copyOf(result), clock.instant().plus(POSITIVE_CACHE), false));
			return Set.copyOf(result);
		} catch (StripeException | RuntimeException e) {
			log.warn("Stripe: currency eligibility could not be checked ({}); online payment is offered in no currency", e.getClass().getSimpleName());
			eligibility.set(new Cached(Set.of(), clock.instant().plus(NEGATIVE_CACHE), true));   // counted from when Stripe gave up, however long that took
			return Set.of();
		}
	}

	/** Stripe's published minimum charge (docs.stripe.com/currencies); unknown currencies are left to Stripe's own validation. */
	@Override
	public Optional<Money> minimumCharge(SupportedCurrency currency) {
		return currency == SupportedCurrency.USD ? Optional.of(Money.of("0.50", currency)) : Optional.empty();
	}

	@Override
	public Session createSession(Request r) {
		if (client == null) {
			throw new DomainRuleViolation("online_payment_unavailable", "Online payment is not available");
		}
		var locale = com.anadepot.core.shared.Languages.of(r.locale() == null ? null : r.locale().toLowerCase(Locale.ROOT));
		var base = config.returnBaseUrl().strip();
		var enc = java.net.URLEncoder.encode(r.reservationReference(), java.nio.charset.StandardCharsets.UTF_8);
		var expiresAt = clock.instant().plus(Duration.ofMinutes(config.checkoutExpirationMinutes()));
		var minor = r.amount().amount().movePointRight(r.amount().currency().fractionDigits()).longValueExact();
		var label = ("ht".equals(locale) ? "Kòmand " : "en".equals(locale) ? "Order " : "Commande ") + r.reservationReference();
		var params = SessionCreateParams.builder()
				.setMode(SessionCreateParams.Mode.PAYMENT)
				.setUiMode(SessionCreateParams.UiMode.HOSTED_PAGE)
				// Stripe's Adaptive Pricing would show/charge the customer in THEIR currency: an automatic conversion, which this business never does
				.setAdaptivePricing(SessionCreateParams.AdaptivePricing.builder().setEnabled(false).build())
				.setSuccessUrl(base + "/payment/return?reference=" + enc + "&attempt=" + r.attemptId() + "&lang=" + locale)
				.setCancelUrl(base + "/payment/cancelled?reference=" + enc + "&lang=" + locale)
				.setClientReferenceId(r.attemptId().toString())
				.setExpiresAt(expiresAt.getEpochSecond())
				.putMetadata("attempt_id", r.attemptId().toString())
				.setPaymentIntentData(SessionCreateParams.PaymentIntentData.builder().setDescription("Ana Dépôt — " + label).putMetadata("attempt_id", r.attemptId().toString()).build())
				.addLineItem(SessionCreateParams.LineItem.builder().setQuantity(1L).setPriceData(SessionCreateParams.LineItem.PriceData.builder()
						.setCurrency(r.amount().currency().name().toLowerCase(Locale.ROOT)).setUnitAmount(minor)
						.setProductData(SessionCreateParams.LineItem.PriceData.ProductData.builder().setName(label).build()).build()).build());
		// Stripe has no Haitian Creole page: it then picks from the browser
		if ("fr".equals(locale)) {
			params.setLocale(SessionCreateParams.Locale.FR);
		} else if ("en".equals(locale)) {
			params.setLocale(SessionCreateParams.Locale.EN);
		}
		if (r.customerEmail() != null && !r.customerEmail().isBlank()) {
			params.setCustomerEmail(r.customerEmail().strip());
		}
		try {
			var session = client.v1().checkout().sessions().create(params.build(), RequestOptions.builder().setIdempotencyKey("ana-attempt-" + r.attemptId()).build());
			if (session.getUrl() == null || session.getId() == null) {
				throw new DomainRuleViolation("payment_provider_error", "The payment provider did not return a checkout page");
			}
			return new Session(session.getId(), session.getUrl(), session.getExpiresAt() == null ? expiresAt : Instant.ofEpochSecond(session.getExpiresAt()));
		} catch (StripeException e) {
			log.warn("Stripe: checkout session was refused (status {}, code {})", e.getStatusCode(), e.getCode());
			if ("amount_too_small".equals(e.getCode())) {
				throw new DomainRuleViolation("amount_below_minimum", "The amount is below the minimum the payment provider accepts");
			}
			if ("currency_not_supported".equals(e.getCode())) {
				throw new DomainRuleViolation("currency_not_available_online", "Online payment is not available in this currency");
			}
			throw new DomainRuleViolation("payment_provider_error", "The payment provider could not open the payment page. Try again later.");
		}
	}
}
