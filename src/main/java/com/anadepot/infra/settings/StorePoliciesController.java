package com.anadepot.infra.settings;

import com.anadepot.infra.config.AnaProperties;
import com.anadepot.infra.payment.StripeProperties;
import com.anadepot.infra.reservation.ReservationPolicyProperties;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public facts the storefront needs from one place: the terms label in force, and that payment is taken at pickup.
 * The legal text itself lives in the storefront. Nothing here is a payment method the store has not switched on.
 */
@RestController
@RequestMapping("/api/v1/store/policies")
class StorePoliciesController {

	private final AnaProperties properties;
	private final StripeProperties stripe;
	private final ReservationPolicyProperties reservations;
	private final com.anadepot.core.settings.service.OrderTermsService terms;

	StorePoliciesController(AnaProperties properties, StripeProperties stripe, ReservationPolicyProperties reservations, com.anadepot.core.settings.service.OrderTermsService terms) {
		this.terms = terms;
		this.properties = properties;
		this.stripe = stripe;
		this.reservations = reservations;
	}

	record PoliciesResponse(String termsVersion, String termsUrl, boolean termsRequired, boolean payAtPickup, boolean onlineCardEnabled, int pendingReviewHours, int guestMaxUnits) {
	}

	@GetMapping
	PoliciesResponse get() {
		var published = terms.current();
		// termsRequired: the SERVER will refuse an order that does not accept these terms. No terms published = nothing to accept and nothing blocks ordering.
		return new PoliciesResponse(published.version(), published.url(), published.published(), true, stripe.enabled(), (int) reservations.pendingReviewTtl().toHours(), reservations.guestMaxUnits());
	}
}
