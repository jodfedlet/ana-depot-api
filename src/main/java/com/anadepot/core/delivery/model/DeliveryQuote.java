package com.anadepot.core.delivery.model;

import com.anadepot.core.shared.money.Money;
import java.util.List;

/** The store's answer for one address and one order amount. {@code zone} and {@code rate} are set whenever a zone was found, even if the order cannot use it yet. */
public record DeliveryQuote(Status status, DeliveryZone zone, ZoneRate rate) {

	public enum Status {
		AVAILABLE,
		/** The store does not deliver at all right now. */
		DISABLED,
		/** No zone covers this address. */
		OUTSIDE_AREA,
		/** The covering zone is not taking orders for now. */
		ZONE_PAUSED,
		/** The covering zone has no fee in the order's currency. */
		CURRENCY_NOT_SERVED,
		/** The order is below the zone's minimum. */
		BELOW_MINIMUM
	}

	public boolean available() {
		return status == Status.AVAILABLE;
	}

	/** The most specific zone that covers the address decides; INACTIVE zones do not exist for customers. */
	public static DeliveryQuote resolve(boolean deliveryEnabled, List<DeliveryZone> zones, DeliveryAddress address, Money itemsSubtotal) {
		if (!deliveryEnabled) {
			return new DeliveryQuote(Status.DISABLED, null, null);
		}
		DeliveryZone best = null;
		int bestMatch = 0;
		for (var zone : zones) {
			if (zone.status() == ZoneStatus.INACTIVE) {
				continue;
			}
			int match = zone.match(address);
			if (match > bestMatch) {
				best = zone;
				bestMatch = match;
			}
		}
		if (best == null) {
			return new DeliveryQuote(Status.OUTSIDE_AREA, null, null);
		}
		var rate = best.rate(itemsSubtotal.currency()).orElse(null);
		if (best.status() == ZoneStatus.PAUSED) {
			return new DeliveryQuote(Status.ZONE_PAUSED, best, rate);
		}
		if (rate == null) {
			return new DeliveryQuote(Status.CURRENCY_NOT_SERVED, best, null);
		}
		if (rate.minimumOrder() != null && itemsSubtotal.isLessThan(rate.minimumOrder())) {
			return new DeliveryQuote(Status.BELOW_MINIMUM, best, rate);
		}
		return new DeliveryQuote(Status.AVAILABLE, best, rate);
	}
}
