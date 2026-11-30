package com.anadepot.core.payment.model;

import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.money.Money;
import java.time.Instant;
import java.util.UUID;

/** One line of the verification history: who did what, when, with which receipt and (for a decision) which reason or verified amount. Never edited. */
public record ManualPaymentEvent(UUID id, UUID manualPaymentId, ManualPaymentEventType type, ManualPaymentStatus from, ManualPaymentStatus to, Actor actor, String reason, UUID receiptId,
		Money amount, Instant at) {
}
