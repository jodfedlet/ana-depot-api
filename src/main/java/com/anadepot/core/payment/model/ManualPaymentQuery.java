package com.anadepot.core.payment.model;

import java.util.Set;
import java.util.UUID;

/** Staff queue filters (combined with AND). {@code statuses} empty = every status; {@code search}: part of the reservation reference. */
public record ManualPaymentQuery(Set<ManualPaymentStatus> statuses, PaymentMethod method, UUID reservationId, String search, Boolean requiresAttention) {

	public ManualPaymentQuery {
		statuses = statuses == null ? Set.of() : Set.copyOf(statuses);
	}
}
