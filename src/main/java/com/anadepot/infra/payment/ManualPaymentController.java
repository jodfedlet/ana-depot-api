package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentEventType;
import com.anadepot.core.payment.model.ManualPaymentReceipt;
import com.anadepot.core.payment.service.ManualPaymentService;
import com.anadepot.core.payment.service.ManualPaymentService.ReceiptUpload;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.reservation.model.ReservationStatus;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.core.shared.NotFoundException;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * The customer's side of a MonCash / NatCash payment (docs/payments-manual.md). The customer can read the instructions and the state, send a receipt and look at their own receipt; there
 * is NO endpoint that confirms, rejects or changes an amount: the amount comes from the reservation, and confirmation is a staff action ({@code AdminManualPaymentController}).
 * Ownership is the reservation lookup rule: reference + phone, or the signed-in owner. The storage key of a receipt is never part of any response.
 */
@RestController
class ManualPaymentController {

	record StatusRequest(String phone) {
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
	private final com.anadepot.infra.ratelimit.ReferenceAttemptGuard referenceGuard;

	ManualPaymentController(ManualPaymentService manual, com.anadepot.infra.ratelimit.ReferenceAttemptGuard referenceGuard) {
		this.manual = manual;
		this.referenceGuard = referenceGuard;
	}

	/** The state of the caller's MonCash / NatCash payment; {@code payment} is null for a reservation-only order. */
	@PostMapping("/api/v1/reservations/{reference}/manual-payment/status")
	Response status(@PathVariable String reference, @RequestBody(required = false) StatusRequest body, Authentication authentication) {
		var access = access(reference, body == null ? null : body.phone(), authentication);
		var found = guarded(access, manual::view);
		if (found.isEmpty()) {
			return new Response(reference, null, null);
		}
		return response(found.get());
	}

	@PostMapping(path = "/api/v1/reservations/{reference}/manual-payment/receipt", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	ResponseEntity<Response> submit(@PathVariable String reference, @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestPart(value = "file", required = false) MultipartFile file,
			@RequestParam(value = "phone", required = false) String phone, Authentication authentication, jakarta.servlet.http.HttpServletRequest request) throws IOException {
		// SEC-015: the phone is half of the ownership proof; in a query string it would end up in proxy, CDN and access logs. Only the form field is accepted.
		if (phoneInQuery(request.getQueryString())) {
			throw new FieldValidationException(List.of(new FieldIssue("phone", "not_allowed_in_query")));
		}
		var access = access(reference, phone, authentication);
		if (file == null || file.isEmpty()) {
			throw new FieldValidationException(List.of(new FieldIssue("file", "required")));
		}
		var upload = new ReceiptUpload(file.getBytes(), file.getContentType());
		var view = guarded(access, a -> manual.submitReceipt(a, upload, key));
		return ResponseEntity.status(HttpStatus.CREATED).body(response(view));
	}

	/** POST so the phone number never appears in a URL. The owner previews their own receipt; the response is never cached. */
	@PostMapping("/api/v1/reservations/{reference}/manual-payment/receipts/{receiptId}/content")
	ResponseEntity<byte[]> content(@PathVariable String reference, @PathVariable UUID receiptId, @RequestBody(required = false) StatusRequest body, Authentication authentication) {
		var content = guarded(access(reference, body == null ? null : body.phone(), authentication), a -> manual.receipt(a, receiptId));
		return ReceiptResponses.of(content);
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

	/** SEC-003 / SEC-005: every phone proof on this endpoint goes through the shared per-reference failed-attempt throttle. */
	private <T> T guarded(ReservationAccess access, java.util.function.Function<ReservationAccess, T> action) {
		return referenceGuard.attempt(access.reference(), access.userId(), access.phone(), phone -> action.apply(new ReservationAccess(access.reference(), phone, access.userId())));
	}

	static boolean phoneInQuery(String query) {
		if (query == null || query.isBlank()) {
			return false;
		}
		for (var pair : query.split("&")) {
			var name = java.net.URLDecoder.decode(pair.split("=", 2)[0], java.nio.charset.StandardCharsets.UTF_8).strip();
			if (name.equalsIgnoreCase("phone")) {
				return true;
			}
		}
		return false;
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
