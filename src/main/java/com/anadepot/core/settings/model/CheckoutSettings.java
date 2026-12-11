package com.anadepot.core.settings.model;

import java.time.Instant;
import java.util.UUID;

/**
 * What the store offers at checkout besides its pickup settings: home delivery on or off, which cash payments it accepts, and whether card payment is offered (it also needs the server's card
 * configuration). Each switch stands on its own. Defaults keep the behaviour that existed before the setting: cash at pickup accepted, card offered when configured, no delivery and no cash
 * on delivery until the owner switches them on.
 */
public record CheckoutSettings(boolean deliveryEnabled, boolean cashAtPickup, boolean cashOnDelivery, boolean cardPayments, Long version, Instant updatedAt, UUID updatedBy) {

	public static CheckoutSettings defaults() {
		return new CheckoutSettings(false, true, false, true, null, null, null);
	}

	public CheckoutSettings withAudit(Long version, Instant updatedAt, UUID updatedBy) {
		return new CheckoutSettings(deliveryEnabled, cashAtPickup, cashOnDelivery, cardPayments, version, updatedAt, updatedBy);
	}
}
