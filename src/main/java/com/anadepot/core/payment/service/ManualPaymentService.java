package com.anadepot.core.payment.service;

import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentReceipt;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.reservation.model.Reservation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The customer's side of a MonCash / NatCash payment. Nothing here can mark a payment confirmed: a receipt only moves it to RECEIPT_SUBMITTED. Ownership is the reservation lookup rule
 * (reference + phone, or the signed-in owner); an unknown reference, a wrong phone and somebody else's reservation are the same {@code reservation_not_found}.
 */
public interface ManualPaymentService {

	/** The payment of the caller's reservation, or empty when it is reservation-only. */
	Optional<CustomerView> view(ReservationAccess access);

	/**
	 * Stores a receipt in private storage and moves the payment to RECEIPT_SUBMITTED. Requires an idempotency key. Refused unless the payment is awaiting a receipt, a corrected
	 * receipt was requested, or a rejection allowed resubmission, and the reservation is still open.
	 */
	CustomerView submitReceipt(ReservationAccess access, ReceiptUpload file, String idempotencyKey);

	/** A receipt of the caller's own payment (for preview). */
	ReceiptContent receipt(ReservationAccess access, UUID receiptId);

	record ReceiptUpload(byte[] bytes, String contentType) {
	}

	record ReceiptContent(byte[] bytes, String contentType) {
	}

	record CustomerView(Reservation reservation, ManualPayment payment, List<ManualPaymentReceipt> receipts, List<ManualPaymentEvent> events) {
	}
}
