package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.model.PaymentMethodSetting;
import com.anadepot.core.payment.repository.PaymentMethodSettingsRepository;
import com.anadepot.core.shared.DomainRuleViolation;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
class PaymentMethodSettingsRepositoryAdapter implements PaymentMethodSettingsRepository {

	private static final List<PaymentMethod> METHODS = List.of(PaymentMethod.MONCASH, PaymentMethod.NATCASH);

	private final PaymentMethodSettingJpaRepository jpa;

	PaymentMethodSettingsRepositoryAdapter(PaymentMethodSettingJpaRepository jpa) {
		this.jpa = jpa;
	}

	@Override
	public List<PaymentMethodSetting> all() {
		return METHODS.stream().map(m -> find(m).orElse(PaymentMethodSetting.unconfigured(m))).toList();
	}

	@Override
	public Optional<PaymentMethodSetting> find(PaymentMethod method) {
		return jpa.findById(method).map(PaymentMethodSettingsRepositoryAdapter::toDomain);
	}

	@Override
	public PaymentMethodSetting save(PaymentMethodSetting s, long expectedVersion) {
		var entity = jpa.findById(s.method()).orElse(null);
		if (entity == null) {
			if (expectedVersion != 0) {
				throw conflict();
			}
			entity = new PaymentMethodSettingEntity();
			entity.method = s.method();
		} else if (entity.version != expectedVersion) {
			throw conflict();
		}
		entity.recipientPhone = s.phone();
		entity.enabled = s.enabled();
		entity.updatedBy = s.updatedBy();
		entity.updatedAt = s.updatedAt();
		try {
			return toDomain(jpa.saveAndFlush(entity));
		} catch (org.springframework.dao.DataIntegrityViolationException | org.springframework.orm.ObjectOptimisticLockingFailureException e) {
			throw conflict();   // two administrators creating the first row at once, or the version moved between the check and the write
		}
	}

	private static DomainRuleViolation conflict() {
		return new DomainRuleViolation("concurrent_update", "The payment settings were changed by someone else. Reload and try again.");
	}

	private static PaymentMethodSetting toDomain(PaymentMethodSettingEntity e) {
		return new PaymentMethodSetting(e.method, e.recipientPhone, e.enabled, e.version, e.updatedBy, e.updatedAt);
	}
}
