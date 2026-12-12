package com.anadepot.core.reservation.service;

import java.time.Duration;

/**
 * Abuse limits for orders (SEC-001). An order holds stock from the moment it is submitted until staff review it, so the stock one submitter can hold while it waits for review is
 * bounded. A guest is identified by dial code + phone (NOT verified: the guest caps slow abuse down but cannot stop someone who invents numbers; the per-address submit rate limit
 * is the other half). A signed-in customer is identified by their account.
 * <ul>
 * <li>{@code guestMaxUnitsPerItem} / {@code customerMaxUnitsPerItem}: units of one product (or variant) that one submitter may hold in orders WAITING FOR REVIEW, this order included.</li>
 * <li>{@code guestMaxPending} / {@code customerMaxPending}: orders waiting for review per submitter.</li>
 * <li>{@code maxUnitsPerOrder}: units in one order, for everyone.</li>
 * </ul>
 * Orders the store has accepted no longer count: a confirmed order is a real sale, not a hold nobody looked at. Pending review expires on its own after {@code pendingReviewTtl};
 * a ready reservation still uses the pickup hold.
 */
public record ReservationLimits(int guestMaxUnitsPerItem, int guestMaxPending, Duration pendingReviewTtl, int customerMaxUnitsPerItem, int customerMaxPending,
		int maxUnitsPerOrder) {

	public ReservationLimits {
		if (guestMaxUnitsPerItem < 1 || guestMaxPending < 1) {
			throw new IllegalArgumentException("Reservation guest limits must be at least 1");
		}
		if (customerMaxUnitsPerItem < 1 || customerMaxPending < 1 || maxUnitsPerOrder < 1) {
			throw new IllegalArgumentException("Reservation customer and order limits must be at least 1");
		}
		if (pendingReviewTtl == null || pendingReviewTtl.isNegative() || pendingReviewTtl.isZero()) {
			throw new IllegalArgumentException("Pending review lifetime must be positive");
		}
	}
}
