package com.anadepot.core.payment.service;

import com.anadepot.core.payment.model.LedgerEntry;
import com.anadepot.core.payment.model.Payment;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.money.Money;
import java.util.UUID;

/**
 * Payments at pickup. A payment settles ONLY the balance of its own currency; the reservation is PAID when every
 * currency is settled. Every write needs an idempotency key. Financial corrections are new ledger entries (reversal,
 * adjustment), never edits. Who may call these is an authorization concern (roles are undecided) and not decided here.
 */
public interface PaymentService {

	Payment record(RecordPaymentCommand command);

	/** Cancels a recorded payment with a compensating ledger entry. Allowed only while the reservation is READY_FOR_PICKUP (conservative; policy undecided). */
	Payment reverse(UUID paymentId, String reason, Actor actor, String idempotencyKey);

	/** Signed correction of what was paid in one currency; reason mandatory. READY_FOR_PICKUP only. */
	LedgerEntry adjust(UUID reservationId, Money signedAmount, String reason, Actor actor, String idempotencyKey);

	/**
	 * Posts money the PROVIDER confirmed (verified event): a payment of method STRIPE_CHECKOUT plus its ledger entry. Unlike a
	 * staff payment it is posted whatever the reservation status or balance is, because the money already moved; the caller flags what needs a human.
	 * The caller holds the reservation lock and guarantees "once" (see OnlinePaymentService); it runs in the caller's transaction.
	 */
	Payment recordProviderPayment(UUID reservationId, Money amount, String providerReference);

	/**
	 * Posts MonCash / NatCash money that STAFF verified from a receipt: a payment of that method plus its ledger entry, recorded by the verifying staff member. Unlike a cash payment it is
	 * allowed before the reservation is ready (the customer pays up front), but never above what is still due in its currency ({@code balance_changed}). The caller holds the reservation
	 * lock and guarantees "once" (the manual payment's own state machine); it runs in the caller's transaction.
	 */
	Payment recordVerifiedManualPayment(UUID reservationId, Money amount, com.anadepot.core.payment.model.PaymentMethod method, String reference, Actor verifier);

	ReconciliationReport reconcile(UUID reservationId);
}
