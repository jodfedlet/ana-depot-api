package com.anadepot.core.reservation.model;

import com.anadepot.core.delivery.model.DeliveryAddress;
import com.anadepot.core.shared.money.Money;
import java.util.UUID;

/** The delivery promised when the order was placed: zone, fee, address and delay are snapshots, so a later change of the zone never rewrites an order. */
public record DeliveryDetails(UUID zoneId, String zoneName, Money fee, DeliveryAddress address, Integer minDays, Integer maxDays) {
}
