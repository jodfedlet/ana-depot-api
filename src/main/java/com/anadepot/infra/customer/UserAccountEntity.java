package com.anadepot.infra.customer;

import com.anadepot.core.customer.model.AccountStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_accounts")
class UserAccountEntity {

	@Id
	UUID authUserId;
	@Enumerated(EnumType.STRING)
	@Column(length = 12)
	AccountStatus status;
	String preferredCurrency;
	String preferredLocale;
	Instant statusChangedAt;
	UUID statusChangedBy;
	String email;
	String displayName;
	Instant onboardedAt;
	Instant createdAt;
	Instant updatedAt;
	@jakarta.persistence.Version
	Long version;

	protected UserAccountEntity() {
	}
}
