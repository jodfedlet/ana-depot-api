package com.anadepot.core.reservation.service;

import java.time.Duration;

/**
 * Abuse limits for reservations. Guest caps apply only when the caller has no authenticated customer id.
 * Pending review expires on its own; a ready reservation still uses the pickup hold.
 */
public record ReservationLimits(int guestMaxUnitsPerItem, int guestMaxPending, Duration pendingReviewTtl) {

	public ReservationLimits {
		if (guestMaxUnitsPerItem < 1 || guestMaxPending < 1) {
			throw new IllegalArgumentException("Reservation guest limits must be at least 1");
		}
		if (pendingReviewTtl == null || pendingReviewTtl.isNegative() || pendingReviewTtl.isZero()) {
			throw new IllegalArgumentException("Pending review lifetime must be positive");
		}
	}
}
