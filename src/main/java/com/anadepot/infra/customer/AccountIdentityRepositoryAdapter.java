package com.anadepot.infra.customer;

import com.anadepot.core.customer.model.AccountIdentity;
import com.anadepot.core.customer.model.AccountStatus;
import com.anadepot.core.customer.repository.AccountIdentityRepository;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
class AccountIdentityRepositoryAdapter implements AccountIdentityRepository {

	private final UserAccountJpaRepository jpa;
	private final Clock clock;

	AccountIdentityRepositoryAdapter(UserAccountJpaRepository jpa, Clock clock) {
		this.jpa = jpa;
		this.clock = clock;
	}

	@Override
	@Transactional(readOnly = true)
	public Optional<AccountIdentity> find(UUID userId) {
		return jpa.findById(userId).map(AccountIdentityRepositoryAdapter::toDomain);
	}

	@Override
	public Optional<AccountIdentity> findForUpdate(UUID userId) {
		return jpa.lockById(userId).map(AccountIdentityRepositoryAdapter::toDomain);
	}

	@Override
	public AccountIdentity save(AccountIdentity identity) {
		var now = clock.instant();
		var e = jpa.findById(identity.userId()).orElseGet(() -> {
			var fresh = new UserAccountEntity();
			fresh.authUserId = identity.userId();
			fresh.status = AccountStatus.ACTIVE;
			fresh.createdAt = now;
			return fresh;
		});
		e.email = identity.email();
		e.displayName = identity.displayName();
		e.onboardedAt = identity.onboardedAt();
		e.updatedAt = now;
		return toDomain(jpa.saveAndFlush(e));
	}

	private static AccountIdentity toDomain(UserAccountEntity e) {
		return new AccountIdentity(e.authUserId, e.email, e.displayName, e.onboardedAt, e.preferredLocale);
	}
}
