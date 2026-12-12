package com.anadepot.infra.reservation;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.reservation.service.ReservationService;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.infra.ratelimit.ClientIpResolver;
import com.anadepot.infra.ratelimit.RateLimitExceededException;
import com.anadepot.infra.ratelimit.RateLimiter;
import com.anadepot.infra.reservation.ReservationRequests.CreateReservationRequest;
import com.anadepot.infra.reservation.ReservationRequests.LookupRequest;
import com.anadepot.infra.security.Actors;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Guest-friendly reservation endpoints (no account needed). A valid bearer token, when sent, makes the reservation the signed-in
 * customer's own; an invalid or expired token is a 401, not a silent downgrade to guest. Never takes prices from the client.
 */
@RestController
@RequestMapping("/api/v1/reservations")
class ReservationController {

	private static final Pattern REFERENCE = Pattern.compile("ANA-[A-Z2-9]{6,12}");
	private static final String NOT_FOUND_CODE = "reservation_not_found";
	private static final String NOT_FOUND_MESSAGE = "No reservation matches this reference and phone number.";

	private final ReservationService reservations;
	private final RateLimiter limiter;
	private final com.anadepot.infra.config.AnaProperties properties;
	private final CustomerViews views;
	private final com.anadepot.core.settings.service.OrderTermsService orderTerms;
	private final com.anadepot.core.payment.service.PaymentChoiceService paymentChoice;
	private final com.anadepot.core.delivery.model.HaitiDivisions divisions;

	ReservationController(ReservationService reservations, RateLimiter limiter, com.anadepot.infra.config.AnaProperties properties, CustomerViews views,
			com.anadepot.core.settings.service.OrderTermsService orderTerms, com.anadepot.core.payment.service.PaymentChoiceService paymentChoice,
			com.anadepot.core.delivery.model.HaitiDivisions divisions) {
		this.divisions = divisions;
		this.paymentChoice = paymentChoice;
		this.orderTerms = orderTerms;
		this.views = views;
		this.reservations = reservations;
		this.limiter = limiter;
		this.properties = properties;
	}

	/** {@code Idempotency-Key} is REQUIRED: a customer on a poor connection retries, and must never create two reservations. */
	@PostMapping
	ResponseEntity<CustomerReservationView> submit(@RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
			@RequestBody CreateReservationRequest body, Authentication authentication) {
		if (idempotencyKey == null || idempotencyKey.isBlank()) {
			throw new DomainRuleViolation("idempotency_key_required", "The Idempotency-Key header is required to create a reservation");
		}
		Actors.refuseSuspended(authentication);
		var terms = orderTerms.current();   // the PUBLISHED terms: the server, not the browser, decides whether acceptance is required
		var command = ReservationRequests.toCommand(body, Actors.customerOrGuest(authentication), idempotencyKey, terms.published(), divisions).withTermsVersion(terms.version())
				.withTermsAcknowledged(terms.published() || Boolean.TRUE.equals(body.acknowledgedTerms()));
		return ResponseEntity.status(HttpStatus.CREATED).body(views.detail(reservations.submit(command)));
	}

	/**
	 * POST (the phone number must not appear in a URL or access log). The reference alone is never enough. An unknown reference, a
	 * malformed reference and a wrong phone number all produce the SAME 404, so the endpoint cannot be used to find which references exist.
	 */
	@PostMapping("/lookup")
	CustomerReservationView lookup(@RequestBody LookupRequest body, Authentication authentication) {
		var issues = new java.util.ArrayList<FieldIssue>();
		if (body == null || body.reference() == null || body.reference().isBlank()) {
			issues.add(new FieldIssue("reference", "required"));
		} else if (body.reference().length() > 40) {
			issues.add(new FieldIssue("reference", "too_long"));
		}
		if (body == null || body.phone() == null || body.phone().isBlank()) {
			issues.add(new FieldIssue("phone", "required"));
		} else if (body.phone().length() > 40) {
			issues.add(new FieldIssue("phone", "too_long"));
		}
		if (!issues.isEmpty()) {
			throw new FieldValidationException(issues);
		}
		var reference = body.reference().strip().toUpperCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
		if (!REFERENCE.matcher(reference).matches()) {
			throw notFound();
		}
		// Failed attempts only, and only for anonymous callers. A correct phone (or a signed-in session) must not lock the customer out.
		boolean anonymous = anonymous(authentication);
		guardReference(reference, anonymous);
		var found = reservations.lookup(reference, body.phone());
		if (found.isEmpty()) {
			if (anonymous) {
				limiter.check("reservation.lookup.reference", "ref:" + reference);
			}
			throw notFound();
		}
		return views.detail(found.get());
	}

	record CancelRequest(String reference, String phone, String reason) {

		/** Personal text and a phone number: never printed. */
		@Override
		public String toString() {
			return "CancelRequest[redacted]";
		}
	}

	/**
	 * D7 (owner-approved): the customer cancels their own reservation until the store starts preparing it. The same ownership proof as {@code /lookup} (reference AND phone; an unknown
	 * reference, a malformed one and a wrong phone all answer the same 404, and the same per-reference throttle applies). A reason is required.
	 */
	@PostMapping("/cancel")
	CustomerReservationView cancel(@RequestBody CancelRequest body, Authentication authentication) {
		var issues = new java.util.ArrayList<FieldIssue>();
		if (body == null || body.reference() == null || body.reference().isBlank()) {
			issues.add(new FieldIssue("reference", "required"));
		} else if (body.reference().length() > 40) {
			issues.add(new FieldIssue("reference", "too_long"));
		}
		if (body == null || body.phone() == null || body.phone().isBlank()) {
			issues.add(new FieldIssue("phone", "required"));
		} else if (body.phone().length() > 40) {
			issues.add(new FieldIssue("phone", "too_long"));
		}
		if (body == null || body.reason() == null || body.reason().isBlank()) {
			issues.add(new FieldIssue("reason", "required"));
		} else if (body.reason().strip().length() > 300) {
			issues.add(new FieldIssue("reason", "too_long"));
		}
		if (!issues.isEmpty()) {
			throw new FieldValidationException(issues);
		}
		var reference = body.reference().strip().toUpperCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
		if (!REFERENCE.matcher(reference).matches()) {
			throw notFound();
		}
		boolean anonymous = anonymous(authentication);
		guardReference(reference, anonymous);
		try {
			return views.detail(reservations.cancelByCustomer(reference, body.phone(), Actors.customerOrGuest(authentication), body.reason()));
		} catch (NotFoundException e) {
			if (anonymous) {
				limiter.check("reservation.lookup.reference", "ref:" + reference);
			}
			throw notFound();   // whatever was not found (reference or phone), the answer is identical
		}
	}

	record PaymentMethodRequest(String phone, String method) {

		/** A phone number: never printed. */
		@Override
		public String toString() {
			return "PaymentMethodRequest[redacted]";
		}
	}

	/**
	 * The customer chooses another way to pay an open, unpaid order (for example after an online payment failed). The same order is kept: no second order, no second stock hold. Proof of
	 * ownership as for payments: the signed-in owner, or the phone number; every failure is the same 404.
	 */
	@PostMapping("/{reference}/payment-method")
	CustomerReservationView changePaymentMethod(@org.springframework.web.bind.annotation.PathVariable String reference, @RequestBody(required = false) PaymentMethodRequest body,
			Authentication authentication) {
		boolean anonymous = anonymous(authentication);
		var phone = body == null ? null : body.phone();
		var issues = new java.util.ArrayList<FieldIssue>();
		if (anonymous && (phone == null || phone.isBlank())) {
			issues.add(new FieldIssue("phone", "required"));
		} else if (phone != null && phone.length() > 40) {
			issues.add(new FieldIssue("phone", "too_long"));
		}
		PaymentMethod method = null;
		var chosen = body == null || body.method() == null ? "" : body.method().strip().toUpperCase(java.util.Locale.ROOT);
		try {
			method = chosen.equals("PAY_LATER") ? PaymentMethod.CASH_AT_PICKUP : PaymentMethod.valueOf(chosen);
		} catch (IllegalArgumentException e) {
			issues.add(new FieldIssue("method", chosen.isEmpty() ? "required" : "invalid"));
		}
		if (!issues.isEmpty()) {
			throw new FieldValidationException(issues);
		}
		var normalized = reference.strip().toUpperCase(java.util.Locale.ROOT);
		if (!REFERENCE.matcher(normalized).matches()) {
			throw notFound();
		}
		guardReference(normalized, anonymous);
		try {
			var userId = anonymous ? null : java.util.UUID.fromString(authentication.getName());
			return views.detail(paymentChoice.choose(new ReservationAccess(normalized, phone, userId), method, Actors.customerOrGuest(authentication)));
		} catch (NotFoundException e) {
			if (anonymous) {
				limiter.check("reservation.lookup.reference", "ref:" + normalized);
			}
			throw notFound();
		}
	}

	/** Already-full windows refuse the attempt. The attempt itself is counted only when it fails, by the caller. */
	private void guardReference(String reference, boolean anonymous) {
		if (anonymous && limiter.atLimit("reservation.lookup.reference", "ref:" + reference)) {
			var decision = limiter.check("reservation.lookup.reference", "ref:" + reference);
			throw new RateLimitExceededException(decision.retryAfter().isZero() ? java.time.Duration.ofSeconds(1) : decision.retryAfter());
		}
	}

	private static boolean anonymous(Authentication authentication) {
		return authentication == null || !authentication.isAuthenticated()
				|| authentication instanceof org.springframework.security.authentication.AnonymousAuthenticationToken;
	}

	static NotFoundException notFound() {
		return NotFoundException.withCode(NOT_FOUND_CODE, NOT_FOUND_MESSAGE);
	}
}
