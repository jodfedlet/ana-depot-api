package com.anadepot.infra.customer;

import com.anadepot.core.customer.model.AccountSettings;
import com.anadepot.core.customer.model.AccountStatus;
import com.anadepot.core.customer.repository.AccountSettingsRepository;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.time.Clock;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
class AccountSettingsRepositoryAdapter implements AccountSettingsRepository {

	private final UserAccountJpaRepository jpa;
	private final Clock clock;

	AccountSettingsRepositoryAdapter(UserAccountJpaRepository jpa, Clock clock) {
		this.jpa = jpa;
		this.clock = clock;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<AccountSettings> find(UUID userId) {
		return jpa.findById(userId).map(AccountSettingsRepositoryAdapter::toDomain);
	}

	@Override
	@Transactional(readOnly = true)
	public AccountStatus status(UUID userId) {
		return jpa.findStatus(userId).orElse(AccountStatus.ACTIVE);
	}

	@Override
	@Transactional(readOnly = true)
	public Map<UUID, AccountStatus> statuses(Collection<UUID> userIds) {
		if (userIds.isEmpty()) {
			return Map.of();
		}
		return jpa.findStatuses(userIds).stream().collect(Collectors.toMap(UserAccountJpaRepository.StatusRow::authUserId, UserAccountJpaRepository.StatusRow::status));
	}

	@Override
	public AccountSettings save(AccountSettings s) {
		var now = clock.instant();
		var e = jpa.findById(s.userId()).orElseGet(() -> {
			var fresh = new UserAccountEntity();
			fresh.authUserId = s.userId();
			fresh.createdAt = now;
			return fresh;
		});
		e.status = s.status();
		e.preferredCurrency = s.preferredCurrency() == null ? null : s.preferredCurrency().name();
		e.preferredLocale = s.preferredLocale();
		e.statusChangedAt = s.statusChangedAt();
		e.statusChangedBy = s.statusChangedBy();
		e.updatedAt = now;
		return toDomain(jpa.saveAndFlush(e));
	}

	private static AccountSettings toDomain(UserAccountEntity e) {
		return new AccountSettings(e.authUserId, e.status, e.preferredCurrency == null ? null : SupportedCurrency.valueOf(e.preferredCurrency), e.preferredLocale, e.statusChangedAt,
				e.statusChangedBy);
	}
}
