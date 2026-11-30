package com.anadepot.core.payment.model;

import java.time.Instant;
import java.util.UUID;

/**
 * An in-app notification for the team, written in the SAME transaction as the business fact it announces (so it cannot be lost or announce something that did not happen) and
 * deduplicated by {@code dedupeKey}. {@code audience} decides which staff permission may see it. It holds a reservation reference only, never personal data.
 */
public record StaffAlert(UUID id, String dedupeKey, StaffAlertType type, Audience audience, UUID reservationId, UUID manualPaymentId, String reference, Instant createdAt, Instant acknowledgedAt,
		UUID acknowledgedBy) {

	public enum Audience {
		RESERVATIONS, PAYMENTS_VERIFY
	}

	public static StaffAlert of(StaffAlertType type, String dedupeKey, UUID reservationId, UUID manualPaymentId, String reference, Instant now) {
		return new StaffAlert(UUID.randomUUID(), dedupeKey, type, type.audience(), reservationId, manualPaymentId, reference, now, null, null);
	}
}
