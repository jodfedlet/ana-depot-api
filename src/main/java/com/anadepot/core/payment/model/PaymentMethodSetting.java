package com.anadepot.core.payment.model;

import java.time.Instant;
import java.util.UUID;

/**
 * The store's configuration of ONE manual method. It is offered to customers only while {@code enabled} AND it holds a valid canonical number ({@link #available()}); the database
 * refuses an enabled row without a number. {@code phone} is the recipient number the customer pays, never shown in unrelated responses.
 */
public record PaymentMethodSetting(PaymentMethod method, String phone, boolean enabled, long version, UUID updatedBy, Instant updatedAt) {

	public static PaymentMethodSetting unconfigured(PaymentMethod method) {
		return new PaymentMethodSetting(method, null, false, 0, null, null);
	}

	public boolean available() {
		return enabled && phone != null;
	}

	public boolean configured() {
		return phone != null;
	}
}
