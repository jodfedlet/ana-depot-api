package com.anadepot.core.payment.serviceImpl;

import com.anadepot.core.payment.model.HaitianPhone;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.model.PaymentMethodSetting;
import com.anadepot.core.payment.repository.PaymentMethodSettingsRepository;
import com.anadepot.core.payment.repository.ReceiptStorage;
import com.anadepot.core.payment.service.PaymentMethodSettingsService;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.DomainEvent;
import com.anadepot.core.shared.DomainEventRecorder;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.core.shared.TransactionBoundary;
import java.time.Clock;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

public class PaymentMethodSettingsServiceImpl implements PaymentMethodSettingsService {

	private final PaymentMethodSettingsRepository settings;
	private final ReceiptStorage receipts;
	private final AuditRecorder audit;
	private final DomainEventRecorder events;
	private final TransactionBoundary tx;
	private final Clock clock;

	public PaymentMethodSettingsServiceImpl(PaymentMethodSettingsRepository settings, ReceiptStorage receipts, AuditRecorder audit, DomainEventRecorder events, TransactionBoundary tx, Clock clock) {
		this.settings = settings;
		this.receipts = receipts;
		this.audit = audit;
		this.events = events;
		this.tx = tx;
		this.clock = clock;
	}

	@Override
	public List<PaymentMethodSetting> list() {
		return settings.all();
	}

	@Override
	public Set<PaymentMethod> availableMethods() {
		var available = EnumSet.noneOf(PaymentMethod.class);
		if (!receipts.configured()) {
			return available;
		}
		for (var s : settings.all()) {
			if (s.available()) {
				available.add(s.method());
			}
		}
		return available;
	}

	@Override
	public boolean receiptStorageConfigured() {
		return receipts.configured();
	}

	@Override
	public PaymentMethodSetting save(PaymentMethod method, String phone, boolean enabled, long expectedVersion, Actor actor) {
		requireManual(method);
		return tx.inTransaction(() -> {
			var current = settings.find(method).orElse(PaymentMethodSetting.unconfigured(method));
			var next = phone == null || phone.isBlank() ? current.phone() : normalize(phone);
			if (enabled && next == null) {
				throw new FieldValidationException(List.of(new FieldIssue("phone", "required")));
			}
			if (enabled && !receipts.configured()) {
				throw new DomainRuleViolation("receipt_storage_not_configured", "Payment receipts cannot be stored yet: configure the private receipts bucket before offering " + method);
			}
			return persist(current, next, enabled, expectedVersion, actor, enabled ? (current.available() ? "updated" : "enabled") : "disabled");
		});
	}

	@Override
	public PaymentMethodSetting clear(PaymentMethod method, long expectedVersion, Actor actor) {
		requireManual(method);
		return tx.inTransaction(() -> {
			var current = settings.find(method).orElse(PaymentMethodSetting.unconfigured(method));
			return persist(current, null, false, expectedVersion, actor, "cleared");
		});
	}

	private PaymentMethodSetting persist(PaymentMethodSetting current, String phone, boolean enabled, long expectedVersion, Actor actor, String action) {
		var saved = settings.save(new PaymentMethodSetting(current.method(), phone, enabled, current.version(), actor == null ? null : actor.userId(), clock.instant()), expectedVersion);
		var before = new LinkedHashMap<String, Object>();
		before.put("enabled", current.enabled());
		before.put("number", mask(current.phone()));
		var after = new LinkedHashMap<String, Object>();
		after.put("enabled", saved.enabled());
		after.put("number", mask(saved.phone()));
		audit.record(AuditEvent.of("PAYMENT_METHOD_" + action.toUpperCase(java.util.Locale.ROOT), "payment_method", saved.method(), actor, before, after, null));
		var payload = new LinkedHashMap<String, Object>();
		payload.put("method", saved.method().name());
		payload.put("available", saved.available());
		events.record(new DomainEvent("payment_method.configured", "payment_method", java.util.UUID.nameUUIDFromBytes(saved.method().name().getBytes()), saved.version(), payload));
		return saved;
	}

	private static String normalize(String phone) {
		var normalized = HaitianPhone.tryNormalize(phone);
		if (normalized == null) {
			throw new FieldValidationException(List.of(new FieldIssue("phone", "invalid")));
		}
		return normalized;
	}

	private static void requireManual(PaymentMethod method) {
		if (method == null || !method.isManual()) {
			throw new DomainRuleViolation("payment_method_unsupported", "Only MonCash and NatCash are configured here");
		}
	}

	/** Audit entries never hold a full number: only that one is set and its last digits. */
	private static String mask(String phone) {
		return phone == null ? null : "+509****" + phone.substring(phone.length() - 4);
	}
}
