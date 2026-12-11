package com.anadepot.core.delivery.service;

import com.anadepot.core.delivery.model.DeliveryAddress;
import com.anadepot.core.delivery.model.DeliveryQuote;
import com.anadepot.core.delivery.model.DeliveryZone;
import com.anadepot.core.delivery.repository.DeliveryZoneRepository.OrderCount;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.money.Money;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Delivery zones (staff) and the fee for an address (customers and order creation). The fee is always computed here, never accepted from a client. */
public interface DeliveryService {

	/** Is home delivery offered at all right now: switched on AND at least one ACTIVE zone. */
	boolean open();

	DeliveryQuote quote(DeliveryAddress address, Money itemsSubtotal);

	List<DeliveryZone> zones();

	DeliveryZone zone(UUID id);

	Map<UUID, OrderCount> orderCounts();

	DeliveryZone create(DeliveryZone zone, Actor actor);

	DeliveryZone update(DeliveryZone zone, long expectedVersion, Actor actor);

	/** Only a zone no order ever used; otherwise deactivate it ({@code zone_in_use}). */
	void delete(UUID id, long expectedVersion, Actor actor);
}
