package com.anadepot.infra.settings;

import com.anadepot.core.settings.model.CheckoutSettings;
import com.anadepot.core.settings.repository.CheckoutSettingsRepository;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.infra.persistence.Json;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
class CheckoutSettingsRepositoryAdapter implements CheckoutSettingsRepository {

	private static final String KEY = "checkout";

	/** Stored JSON: the switches only; version and authorship are real columns. {@code cardPayments} is absent from rows saved before the switch existed: card was offered then. */
	record Stored(boolean deliveryEnabled, boolean cashAtPickup, boolean cashOnDelivery, Boolean cardPayments) {
	}

	private final StoreSettingJpaRepository jpa;

	CheckoutSettingsRepositoryAdapter(StoreSettingJpaRepository jpa) {
		this.jpa = jpa;
	}

	@Override
	public Optional<CheckoutSettings> find() {
		return jpa.findById(KEY).map(CheckoutSettingsRepositoryAdapter::toDomain);
	}

	@Override
	public CheckoutSettings save(CheckoutSettings settings, Long expectedVersion) {
		var entity = jpa.findById(KEY).orElse(null);
		if (entity == null) {
			if (expectedVersion != null) {
				throw conflict();
			}
			entity = new StoreSettingEntity();
			entity.settingKey = KEY;
		} else if (!Objects.equals(entity.version, expectedVersion)) {
			throw conflict();
		}
		entity.value = Json.write(new Stored(settings.deliveryEnabled(), settings.cashAtPickup(), settings.cashOnDelivery(), settings.cardPayments()));
		entity.updatedBy = settings.updatedBy();
		entity.updatedAt = settings.updatedAt();
		return toDomain(jpa.saveAndFlush(entity));
	}

	private static DomainRuleViolation conflict() {
		return new DomainRuleViolation("concurrent_update", "The checkout settings were changed by someone else. Reload and try again.");
	}

	private static CheckoutSettings toDomain(StoreSettingEntity e) {
		var s = Json.read(e.value, Stored.class);
		return new CheckoutSettings(s.deliveryEnabled(), s.cashAtPickup(), s.cashOnDelivery(), !Boolean.FALSE.equals(s.cardPayments()), e.version, e.updatedAt, e.updatedBy);
	}
}
