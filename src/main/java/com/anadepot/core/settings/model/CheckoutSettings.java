package com.anadepot.core.settings.model;

import java.time.Instant;
import java.util.UUID;

/**
 * What the store offers at checkout besides its pickup settings: home delivery on or off, and which cash payments it accepts. Defaults keep the behaviour that existed before the setting:
 * cash at pickup accepted, no delivery and no cash on delivery until the owner switches them on.
 */
public record CheckoutSettings(boolean deliveryEnabled, boolean cashAtPickup, boolean cashOnDelivery, Long version, Instant updatedAt, UUID updatedBy) {

	public static CheckoutSettings defaults() {
		return new CheckoutSettings(false, true, false, null, null, null);
	}

	public CheckoutSettings withAudit(Long version, Instant updatedAt, UUID updatedBy) {
		return new CheckoutSettings(deliveryEnabled, cashAtPickup, cashOnDelivery, version, updatedAt, updatedBy);
	}
}
