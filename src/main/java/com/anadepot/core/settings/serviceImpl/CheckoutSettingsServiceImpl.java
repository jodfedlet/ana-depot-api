package com.anadepot.core.settings.serviceImpl;

import com.anadepot.core.settings.model.CheckoutSettings;
import com.anadepot.core.settings.repository.CheckoutSettingsRepository;
import com.anadepot.core.settings.service.CheckoutSettingsService;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.TransactionBoundary;
import java.time.Clock;
import java.util.Map;

public class CheckoutSettingsServiceImpl implements CheckoutSettingsService {

	private final CheckoutSettingsRepository settings;
	private final AuditRecorder audit;
	private final TransactionBoundary tx;
	private final Clock clock;

	public CheckoutSettingsServiceImpl(CheckoutSettingsRepository settings, AuditRecorder audit, TransactionBoundary tx, Clock clock) {
		this.settings = settings;
		this.audit = audit;
		this.tx = tx;
		this.clock = clock;
	}

	@Override
	public CheckoutSettings get() {
		return tx.inTransaction(() -> settings.find().orElseGet(CheckoutSettings::defaults));
	}

	@Override
	public CheckoutSettings save(CheckoutSettings candidate, Long expectedVersion, Actor actor) {
		return tx.inTransaction(() -> {
			var before = settings.find().orElseGet(CheckoutSettings::defaults);
			var saved = settings.save(candidate.withAudit(null, clock.instant(), actor.userId()), expectedVersion);
			audit.record(AuditEvent.of("CHECKOUT_SETTINGS_CHANGED", "store_settings", "checkout", actor, summary(before), summary(saved), null));
			return saved;
		});
	}

	private static Map<String, Object> summary(CheckoutSettings s) {
		return Map.of("deliveryEnabled", s.deliveryEnabled(), "cashAtPickup", s.cashAtPickup(), "cashOnDelivery", s.cashOnDelivery(),
				"cardPayments", s.cardPayments());
	}
}
