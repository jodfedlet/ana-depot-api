package com.anadepot.core.payment.service;

import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentQuery;
import com.anadepot.core.payment.model.ManualPaymentReceipt;
import com.anadepot.core.payment.service.ManualPaymentService.ReceiptLink;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.PageResult;
import com.anadepot.core.shared.money.Money;
import java.util.List;
import java.util.UUID;

/**
 * Staff verification of MonCash / NatCash payments. Every decision is an explicit staff action that needs an idempotency key, locks the reservation and then the payment, records who
 * and when, appends to the history, notifies the customer and (for a confirmation) posts the money to the ledger in the SAME transaction. Authorization is enforced by the HTTP layer
 * ({@code PAYMENTS_VERIFY}); the actor recorded here is the verified staff identity.
 */
public interface ManualPaymentAdminService {

	PageResult<Entry> queue(ManualPaymentQuery query, PageRequest page);

	Detail detail(UUID id);

	/** A short-lived download of the current (or a given) receipt for staff. Every download link issued is written to the history. */
	ReceiptLink openReceipt(UUID id, UUID receiptId, Actor actor);

	/** RECEIPT_SUBMITTED -> UNDER_REVIEW. */
	ManualPayment startReview(UUID id, Actor actor, String key);

	/** Posts the verified money to the ledger and confirms. {@code verified} must equal the amount due. */
	ManualPayment confirm(UUID id, Money verified, Actor actor, String key);

	/** The reason is mandatory and is shown to the customer. */
	ManualPayment reject(UUID id, String reason, boolean allowResubmission, Actor actor, String key);

	/** Asks for a corrected receipt (reason mandatory, shown to the customer). */
	ManualPayment requestResubmission(UUID id, String reason, Actor actor, String key);

	long awaitingDecision();

	record Entry(ManualPayment payment, String reference, String customerName) {
	}

	record Detail(ManualPayment payment, Reservation reservation, List<ManualPaymentReceipt> receipts, List<ManualPaymentEvent> events, int sameFileOnOtherPayments) {
	}
}
