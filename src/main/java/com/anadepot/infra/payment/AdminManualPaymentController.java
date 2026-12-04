package com.anadepot.infra.payment;

import com.anadepot.core.customer.repository.AccountIdentityRepository;
import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentQuery;
import com.anadepot.core.payment.model.ManualPaymentStatus;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.service.ManualPaymentAdminService;
import com.anadepot.core.reservation.model.Balance;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import com.anadepot.infra.security.Actors;
import com.anadepot.infra.web.PageResponse;
import com.anadepot.infra.web.QueryParams;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Staff verification of MonCash / NatCash payments ({@code /api/v1/admin/manual-payments}, permission {@code PAYMENTS_VERIFY}: Owner and Manager). Parsing and shaping only; the rules and
 * the single transaction per decision live in {@code ManualPaymentAdminService}. Every write requires an {@code Idempotency-Key}. The acting staff member is the VERIFIED identity of
 * the token, never a value from the body. A receipt is only ever streamed from here (private storage, authorized, never cached).
 */
@RestController
@RequestMapping("/api/v1/admin/manual-payments")
class AdminManualPaymentController {

	record Summary(UUID id, UUID reservationId, String reference, String customerName, String method, String status, String amount, String currency, int receiptCount, boolean requiresAttention,
			Instant createdAt, Instant updatedAt) {
	}

	record ReceiptView(UUID id, int sequence, String contentType, long sizeBytes, Instant submittedAt, boolean current) {
	}

	record EventView(UUID id, String type, String from, String to, String actorKind, UUID actorUserId, String actorName, String reason, UUID receiptId, String amount, String currency, Instant at) {
	}

	record CustomerView(String firstName, String lastName, String dialCode, String phone, String email) {
		@Override
		public String toString() {
			return "CustomerView[redacted]";
		}
	}

	record BalanceView(String currency, String total, String paid, String due) {
	}

	record Detail(UUID id, UUID reservationId, String reference, String reservationStatus, String reservationPaymentStatus, CustomerView customer, String method, String status, String amount,
			String currency, String recipientPhone, boolean resubmissionAllowed, int receiptCount, UUID currentReceiptId, String reason, UUID reviewStartedBy, String reviewStartedByName,
			Instant reviewStartedAt, UUID decidedBy, String decidedByName, Instant decidedAt, String verifiedAmount, String verifiedCurrency, boolean requiresAttention, String attentionReason,
			BalanceView balance, List<ReceiptView> receipts, List<EventView> history, int sameFileOnOtherPayments, Instant createdAt, Instant updatedAt) {
	}

	record Counter(long awaitingDecision) {
	}

	record ConfirmRequest(String amount, String currency) {
	}

	record RejectRequest(String reason, Boolean allowResubmission) {
	}

	record ReasonRequest(String reason) {
	}

	private final ManualPaymentAdminService admin;
	private final AccountIdentityRepository accounts;

	AdminManualPaymentController(ManualPaymentAdminService admin, AccountIdentityRepository accounts) {
		this.admin = admin;
		this.accounts = accounts;
	}

	/** {@code status}: one or several statuses separated by commas (default: every status). {@code q}: part of the reservation reference. */
	@GetMapping
	PageResponse<Summary> list(@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size, @RequestParam(required = false) String status,
			@RequestParam(required = false) String method, @RequestParam(required = false) String q, @RequestParam(required = false) Boolean requiresAttention,
			@RequestParam(required = false) UUID reservationId) {
		var statuses = new LinkedHashSet<ManualPaymentStatus>();
		if (status != null && !status.isBlank()) {
			for (var part : status.split(",")) {
				statuses.add(QueryParams.enumOf(ManualPaymentStatus.class, part.strip(), "status"));
			}
		}
		var parsedMethod = QueryParams.enumOf(PaymentMethod.class, method, "method");
		if (parsedMethod != null && !parsedMethod.isManual()) {
			throw new FieldValidationException(List.of(new FieldIssue("method", "invalid")));
		}
		var result = admin.queue(new ManualPaymentQuery(statuses, parsedMethod, reservationId, q, requiresAttention), new PageRequest(page, size));
		return PageResponse.of(result, AdminManualPaymentController::summary);
	}

	@GetMapping("/awaiting-count")
	Counter awaiting() {
		return new Counter(admin.awaitingDecision());
	}

	@GetMapping("/{id}")
	Detail get(@PathVariable UUID id) {
		return detail(admin.detail(id));
	}

	/** {@code receiptId} may be {@code current}. Every download link issued is written to the payment's history (who looked at which evidence). */
	@PostMapping("/{id}/receipts/{receiptId}/download-url")
	ResponseEntity<ReceiptDownload> receipt(@PathVariable UUID id, @PathVariable String receiptId, Authentication authentication) {
		UUID wanted = "current".equals(receiptId) ? null : parse(receiptId);
		return ReceiptDownload.response(admin.openReceipt(id, wanted, Actors.staff(authentication)));
	}

	@PostMapping("/{id}/start-review")
	Detail startReview(@PathVariable UUID id, @RequestHeader(value = "Idempotency-Key", required = false) String key, Authentication authentication) {
		admin.startReview(id, Actors.staff(authentication), key);
		return detail(admin.detail(id));
	}

	/** The verified amount and currency must equal what is due: the form shows them and the staff member confirms them explicitly. */
	@PostMapping("/{id}/confirm")
	Detail confirm(@PathVariable UUID id, @RequestBody ConfirmRequest body, @RequestHeader(value = "Idempotency-Key", required = false) String key, Authentication authentication) {
		var issues = new ArrayList<FieldIssue>();
		BigDecimal amount = null;
		SupportedCurrency currency = null;
		if (body == null || body.amount() == null || body.amount().isBlank()) {
			issues.add(new FieldIssue("amount", "required"));
		} else {
			try {
				amount = new BigDecimal(body.amount().strip());
			} catch (NumberFormatException e) {
				issues.add(new FieldIssue("amount", "invalid"));
			}
		}
		if (body == null || body.currency() == null || body.currency().isBlank()) {
			issues.add(new FieldIssue("currency", "required"));
		} else {
			try {
				currency = SupportedCurrency.parse(body.currency().strip());
			} catch (RuntimeException e) {
				issues.add(new FieldIssue("currency", "invalid"));
			}
		}
		if (!issues.isEmpty()) {
			throw new FieldValidationException(issues);
		}
		admin.confirm(id, Money.of(amount, currency), Actors.staff(authentication), key);
		return detail(admin.detail(id));
	}

	@PostMapping("/{id}/reject")
	Detail reject(@PathVariable UUID id, @RequestBody RejectRequest body, @RequestHeader(value = "Idempotency-Key", required = false) String key, Authentication authentication) {
		requireReason(body == null ? null : body.reason());
		admin.reject(id, body.reason(), body.allowResubmission() == null || body.allowResubmission(), Actors.staff(authentication), key);
		return detail(admin.detail(id));
	}

	@PostMapping("/{id}/request-resubmission")
	Detail requestResubmission(@PathVariable UUID id, @RequestBody ReasonRequest body, @RequestHeader(value = "Idempotency-Key", required = false) String key, Authentication authentication) {
		requireReason(body == null ? null : body.reason());
		admin.requestResubmission(id, body.reason(), Actors.staff(authentication), key);
		return detail(admin.detail(id));
	}

	private static void requireReason(String reason) {
		if (reason == null || reason.isBlank()) {
			throw new FieldValidationException(List.of(new FieldIssue("reason", "required")));
		}
		if (reason.strip().length() > ManualPayment.MAX_REASON) {
			throw new FieldValidationException(List.of(new FieldIssue("reason", "too_long")));
		}
	}

	private static UUID parse(String id) {
		try {
			return UUID.fromString(id);
		} catch (IllegalArgumentException e) {
			throw new FieldValidationException(List.of(new FieldIssue("receiptId", "invalid")));
		}
	}

	private static Summary summary(ManualPaymentAdminService.Entry e) {
		var p = e.payment();
		return new Summary(p.id(), p.reservationId(), e.reference(), e.customerName(), p.method().name(), p.status().name(), p.expected().amount().toPlainString(), p.expected().currency().name(),
				p.receiptCount(), p.requiresAttention(), p.createdAt(), p.updatedAt());
	}

	private Detail detail(ManualPaymentAdminService.Detail d) {
		var p = d.payment();
		var r = d.reservation();
		var ids = new HashSet<UUID>();
		if (p.reviewStartedBy() != null) {
			ids.add(p.reviewStartedBy());
		}
		if (p.decidedBy() != null) {
			ids.add(p.decidedBy());
		}
		d.events().stream().map(e -> e.actor().userId()).filter(java.util.Objects::nonNull).forEach(ids::add);
		Map<UUID, String> names = new HashMap<>();
		for (var id : ids) {
			accounts.find(id).ifPresent(a -> names.put(id, a.displayName() != null && !a.displayName().isBlank() ? a.displayName() : a.email()));
		}
		Balance b = r.balances().get(p.expected().currency());
		var receipts = d.receipts().stream().map(x -> new ReceiptView(x.id(), x.sequence(), x.contentType(), x.sizeBytes(), x.submittedAt(), x.id().equals(p.currentReceiptId()))).toList();
		var history = d.events().stream().map(e -> event(e, names)).toList();
		return new Detail(p.id(), p.reservationId(), r.reference(), r.status().name(), r.paymentStatus().name(),
				new CustomerView(r.contact().firstName(), r.contact().lastName(), r.contact().dialCode(), r.contact().phone(), r.contact().email()), p.method().name(), p.status().name(),
				p.expected().amount().toPlainString(), p.expected().currency().name(), p.recipientPhone(), p.resubmissionAllowed(), p.receiptCount(), p.currentReceiptId(), p.reason(),
				p.reviewStartedBy(), names.get(p.reviewStartedBy()), p.reviewStartedAt(), p.decidedBy(), names.get(p.decidedBy()), p.decidedAt(),
				p.verified() == null ? null : p.verified().amount().toPlainString(), p.verified() == null ? null : p.verified().currency().name(), p.requiresAttention(), p.attentionReason(),
				b == null ? null : new BalanceView(b.total().currency().name(), b.total().amount().toPlainString(), b.paid().amount().toPlainString(), b.due().amount().toPlainString()), receipts,
				history, d.sameFileOnOtherPayments(), p.createdAt(), p.updatedAt());
	}

	private static EventView event(ManualPaymentEvent e, Map<UUID, String> names) {
		return new EventView(e.id(), e.type().name(), e.from() == null ? null : e.from().name(), e.to().name(), e.actor().kind().name(), e.actor().userId(),
				e.actor().userId() == null ? null : names.get(e.actor().userId()), e.reason(), e.receiptId(), e.amount() == null ? null : e.amount().amount().toPlainString(),
				e.amount() == null ? null : e.amount().currency().name(), e.at());
	}
}
