package com.anadepot.core.customer.model;

import com.anadepot.core.shared.money.SupportedCurrency;
import java.time.Instant;
import java.util.UUID;

/**
 * The application account of one identity-provider user ({@code userId} = the verified token's subject): the status the store decides and the preferences the person chose.
 * {@code preferredCurrency} only chooses which of a product's INDEPENDENT prices is shown first; nothing is ever converted. {@code preferredLocale} is one of {@link com.anadepot.core.shared.Languages#SUPPORTED}.
 * A person who never changed anything has no stored row: {@link #defaults(UUID)}.
 */
public record AccountSettings(UUID userId, AccountStatus status, SupportedCurrency preferredCurrency, String preferredLocale, Instant statusChangedAt, UUID statusChangedBy) {

	public static final java.util.List<String> LOCALES = com.anadepot.core.shared.Languages.SUPPORTED;

	public static AccountSettings defaults(UUID userId) {
		return new AccountSettings(userId, AccountStatus.ACTIVE, null, null, null, null);
	}

	public boolean suspended() {
		return status == AccountStatus.SUSPENDED;
	}

	public AccountSettings withPreferences(SupportedCurrency currency, String locale) {
		return new AccountSettings(userId, status, currency, locale, statusChangedAt, statusChangedBy);
	}

	public AccountSettings withStatus(AccountStatus next, UUID by, Instant at) {
		return new AccountSettings(userId, next, preferredCurrency, preferredLocale, at, by);
	}
}
