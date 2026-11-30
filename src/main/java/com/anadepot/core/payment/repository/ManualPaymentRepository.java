package com.anadepot.core.payment.repository;

import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentQuery;
import com.anadepot.core.payment.model.ManualPaymentReceipt;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.PageResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Port of the manual payment records. Receipts and events are insert-only. */
public interface ManualPaymentRepository {

	ManualPayment insert(ManualPayment payment);

	/** Persists the changed state (optimistic version check as a second line of defence behind the row lock). */
	ManualPayment update(ManualPayment payment);

	Optional<ManualPayment> find(UUID id);

	/** Loads the payment holding a row lock until the transaction ends (always taken AFTER the reservation lock). */
	Optional<ManualPayment> findForUpdate(UUID id);

	/** The live (not cancelled) payment of a reservation, or the latest one. */
	Optional<ManualPayment> findByReservation(UUID reservationId);

	PageResult<ManualPayment> page(ManualPaymentQuery query, PageRequest page);

	ManualPaymentReceipt insertReceipt(ManualPaymentReceipt receipt);

	Optional<ManualPaymentReceipt> findReceipt(UUID id);

	/** Oldest first. */
	List<ManualPaymentReceipt> receipts(UUID manualPaymentId);

	boolean receiptHashExists(UUID manualPaymentId, String sha256);

	/** How many OTHER payments carry a receipt with the same file hash (a staff hint about re-used evidence). */
	int otherPaymentsWithSameFile(UUID manualPaymentId, String sha256);

	ManualPaymentEvent insertEvent(ManualPaymentEvent event);

	Optional<ManualPaymentEvent> findEvent(UUID id);

	/** Oldest first. */
	List<ManualPaymentEvent> events(UUID manualPaymentId);

	/** Number of payments waiting for a staff decision (RECEIPT_SUBMITTED or UNDER_REVIEW). */
	long countAwaitingDecision();
}
