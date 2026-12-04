package com.anadepot.core.payment.service;

import com.anadepot.core.catalog.repository.ObjectStorage;
import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentReceipt;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.reservation.model.Reservation;
import java.time.Instant;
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
	 * Step 1 of sending a receipt: authorizes ONE direct upload to temporary private storage. Requires an idempotency key. Refused unless the payment is awaiting a receipt, a
	 * corrected receipt was requested, or a rejection allowed resubmission, and the reservation is still open.
	 */
	UploadTicket requestReceiptUpload(ReservationAccess access, String contentType, long sizeBytes, String idempotencyKey);

	/**
	 * Step 3 (step 2 is the client's PUT): checks the bytes that really arrived, copies them to the receipts bucket under a new key and moves the payment to RECEIPT_SUBMITTED.
	 * An upload can be completed once; repeating the completion changes nothing.
	 */
	CustomerView completeReceiptUpload(ReservationAccess access, UUID uploadId);

	/** A short-lived download of a receipt of the caller's own payment (for preview). */
	ReceiptLink receipt(ReservationAccess access, UUID receiptId);

	/** Expires abandoned receipt uploads and deletes temporary objects whose upload URL can no longer be used. @return number expired. */
	int expireAbandonedUploads();

	/** {@code upload} is null when this request is a repeat of one whose upload has already been completed. */
	record UploadTicket(UUID uploadId, String contentType, long sizeBytes, ObjectStorage.PresignedUpload upload) {
	}

	/** {@code url} is a temporary secret: it is returned to the authorized caller and never stored or logged. */
	record ReceiptLink(String url, String contentType, Instant expiresAt) {

		@Override
		public String toString() {
			return "ReceiptLink[" + contentType + ", expiresAt=" + expiresAt + "]";
		}
	}

	record CustomerView(Reservation reservation, ManualPayment payment, List<ManualPaymentReceipt> receipts, List<ManualPaymentEvent> events) {
	}
}
