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

	StorePoliciesController(AnaProperties properties, StripeProperties stripe, ReservationPolicyProperties reservations) {
		this.properties = properties;
		this.stripe = stripe;
		this.reservations = reservations;
	}

	record PoliciesResponse(String termsVersion, boolean payAtPickup, boolean onlineCardEnabled, int pendingReviewHours, int guestMaxUnits) {
	}

	@GetMapping
	PoliciesResponse get() {
		var version = properties.legal() == null ? null : properties.legal().termsVersion();
		if (version != null && version.isBlank()) {
			version = null;
		}
		return new PoliciesResponse(version, true, stripe.enabled(), (int) reservations.pendingReviewTtl().toHours(), reservations.guestMaxUnits());
	}
}
