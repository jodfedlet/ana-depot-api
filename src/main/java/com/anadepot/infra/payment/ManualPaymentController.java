package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentEventType;
import com.anadepot.core.payment.model.ManualPaymentReceipt;
import com.anadepot.core.payment.service.ManualPaymentService;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.reservation.model.ReservationStatus;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.core.shared.NotFoundException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The customer's side of a MonCash / NatCash payment (docs/payments-manual.md). The customer can read the instructions and the state, send a receipt and look at their own receipt; there
 * is NO endpoint that confirms, rejects or changes an amount: the amount comes from the reservation, and confirmation is a staff action ({@code AdminManualPaymentController}).
 * Ownership is the reservation lookup rule: reference + phone, or the signed-in owner. The storage key of a receipt is never part of any response.
 */
@RestController
class ManualPaymentController {

	record StatusRequest(String phone) {
	}

	record UploadRequest(String phone, String contentType, Long sizeBytes) {
	}

	record UploadTarget(String url, String method, Map<String, String> headers, Instant expiresAt) {
	}

	/** {@code upload} is null when this request repeats one whose upload has already been completed. */
	record UploadTicketResponse(UUID uploadId, String contentType, long sizeBytes, UploadTarget upload) {
	}

	record ReceiptView(UUID id, int sequence, String contentType, long sizeBytes, Instant submittedAt, boolean current) {
	}

	record HistoryView(String type, String to, String reason, Instant at) {
	}

	/** {@code reason}: why staff rejected the receipt or asked for a corrected one (written for the customer). {@code recipientPhone}: the number shown when the instructions were issued. */
	record PaymentView(UUID id, String method, String status, String amount, String currency, String recipientPhone, boolean canSubmitReceipt, boolean resubmissionAllowed,
			String reason, int receiptsRemaining, List<ReceiptView> receipts, List<HistoryView> history, Instant createdAt, Instant updatedAt) {
	}

	record Response(String reference, String reservationStatus, PaymentView payment) {
	}

	private final ManualPaymentService manual;

	ManualPaymentController(ManualPaymentService manual) {
		this.manual = manual;
	}

	/** The state of the caller's MonCash / NatCash payment; {@code payment} is null for a reservation-only order. */
	@PostMapping("/api/v1/reservations/{reference}/manual-payment/status")
	Response status(@PathVariable String reference, @RequestBody(required = false) StatusRequest body, Authentication authentication) {
		var access = access(reference, body == null ? null : body.phone(), authentication);
		var found = manual.view(access);
		if (found.isEmpty()) {
			return new Response(reference, null, null);
		}
		return response(found.get());
	}

	/**
	 * Sending a receipt is three steps so the file never passes through this server: (1) this ticket (a presigned PUT into PRIVATE temporary storage, key chosen here),
	 * (2) the browser PUTs the file there, (3) complete: the server checks what really arrived and only then records the receipt.
	 */
	@PostMapping("/api/v1/reservations/{reference}/manual-payment/receipt/uploads")
	ResponseEntity<UploadTicketResponse> requestUpload(@PathVariable String reference, @RequestHeader(value = "Idempotency-Key", required = false) String key,
			@RequestBody(required = false) UploadRequest body, Authentication authentication) {
		var access = access(reference, body == null ? null : body.phone(), authentication);
		var issues = new ArrayList<FieldIssue>();
		if (body == null || body.contentType() == null || body.contentType().isBlank() || body.sizeBytes() == null) {
			issues.add(new FieldIssue("file", "required"));
		}
		if (!issues.isEmpty()) {
			throw new FieldValidationException(issues);
		}
		var ticket = manual.requestReceiptUpload(access, body.contentType(), body.sizeBytes(), key);
		var u = ticket.upload();
		var target = u == null ? null : new UploadTarget(u.url(), u.method(), u.headers(), u.expiresAt());
		return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(new UploadTicketResponse(ticket.uploadId(), ticket.contentType(), ticket.sizeBytes(), target));
	}

	@PostMapping("/api/v1/reservations/{reference}/manual-payment/receipt/uploads/{uploadId}/complete")
	ResponseEntity<Response> completeUpload(@PathVariable String reference, @PathVariable UUID uploadId, @RequestBody(required = false) StatusRequest body, Authentication authentication) {
		var view = manual.completeReceiptUpload(access(reference, body == null ? null : body.phone(), authentication), uploadId);
		return ResponseEntity.status(HttpStatus.CREATED).body(response(view));
	}

	/** POST so the phone number never appears in a URL. The owner previews their own receipt through a link that expires quickly; the response is never cached. */
	@PostMapping("/api/v1/reservations/{reference}/manual-payment/receipts/{receiptId}/download-url")
	ResponseEntity<ReceiptDownload> download(@PathVariable String reference, @PathVariable UUID receiptId, @RequestBody(required = false) StatusRequest body, Authentication authentication) {
		return ReceiptDownload.response(manual.receipt(access(reference, body == null ? null : body.phone(), authentication), receiptId));
	}

	private static Response response(ManualPaymentService.CustomerView v) {
		var p = v.payment();
		boolean open = v.reservation().status().isOpen();
		var receipts = v.receipts().stream().map(r -> receipt(r, p)).toList();
		var history = v.events().stream().map(ManualPaymentController::history).toList();
		boolean showReason = p.status() == com.anadepot.core.payment.model.ManualPaymentStatus.REJECTED || p.status() == com.anadepot.core.payment.model.ManualPaymentStatus.RESUBMISSION_REQUIRED;
		var view = new PaymentView(p.id(), p.method().name(), p.status().name(), p.expected().amount().toPlainString(), p.expected().currency().name(), p.recipientPhone(),
				open && p.canSubmitReceipt(), p.resubmissionAllowed(), showReason ? p.reason() : null, Math.max(0, ManualPayment.MAX_RECEIPTS - p.receiptCount()), receipts, history, p.createdAt(),
				p.updatedAt());
		return new Response(v.reservation().reference(), v.reservation().status().name(), view);
	}

	private static ReceiptView receipt(ManualPaymentReceipt r, ManualPayment p) {
		return new ReceiptView(r.id(), r.sequence(), r.contentType(), r.sizeBytes(), r.submittedAt(), r.id().equals(p.currentReceiptId()));
	}

	/** Customer-facing history: what happened and when; the reason only for the decisions that carry one for the customer. No staff identity. */
	private static HistoryView history(ManualPaymentEvent e) {
		boolean customerReason = e.type() == ManualPaymentEventType.REJECTED || e.type() == ManualPaymentEventType.RESUBMISSION_REQUESTED;
		return new HistoryView(e.type().name(), e.to().name(), customerReason ? e.reason() : null, e.at());
	}

	private static ReservationAccess access(String reference, String phone, Authentication authentication) {
		UUID userId = null;
		if (authentication != null && !(authentication instanceof AnonymousAuthenticationToken) && authentication.isAuthenticated()) {
			userId = UUID.fromString(authentication.getName());
		}
		if (userId == null && (phone == null || phone.isBlank())) {
			throw new FieldValidationException(List.of(new FieldIssue("phone", "required")));
		}
		if (reference == null || reference.length() > 40) {
			throw NotFoundException.withCode("reservation_not_found", "No reservation matches this reference and phone number.");
		}
		return new ReservationAccess(reference, phone, userId);
	}
}
