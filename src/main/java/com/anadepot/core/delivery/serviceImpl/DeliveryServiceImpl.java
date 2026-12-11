package com.anadepot.core.delivery.serviceImpl;

import com.anadepot.core.delivery.model.DeliveryAddress;
import com.anadepot.core.delivery.model.DeliveryQuote;
import com.anadepot.core.delivery.model.DeliveryZone;
import com.anadepot.core.delivery.model.ZoneStatus;
import com.anadepot.core.delivery.repository.DeliveryZoneRepository;
import com.anadepot.core.delivery.repository.DeliveryZoneRepository.OrderCount;
import com.anadepot.core.delivery.service.DeliveryService;
import com.anadepot.core.settings.service.CheckoutSettingsService;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.core.shared.TransactionBoundary;
import com.anadepot.core.shared.money.Money;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class DeliveryServiceImpl implements DeliveryService {

	private final DeliveryZoneRepository zones;
	private final CheckoutSettingsService settings;
	private final AuditRecorder audit;
	private final TransactionBoundary tx;
	private final Clock clock;

	public DeliveryServiceImpl(DeliveryZoneRepository zones, CheckoutSettingsService settings, AuditRecorder audit, TransactionBoundary tx, Clock clock) {
		this.zones = zones;
		this.settings = settings;
		this.audit = audit;
		this.tx = tx;
		this.clock = clock;
	}

	@Override
	public boolean open() {
		return tx.inTransaction(() -> settings.get().deliveryEnabled() && zones.findAll().stream().anyMatch(z -> z.status() == ZoneStatus.ACTIVE));
	}

	@Override
	public DeliveryQuote quote(DeliveryAddress address, Money itemsSubtotal) {
		return tx.inTransaction(() -> DeliveryQuote.resolve(settings.get().deliveryEnabled(), zones.findAll(), address, itemsSubtotal));
	}

	@Override
	public List<DeliveryZone> zones() {
		return tx.inTransaction(zones::findAll);
	}

	@Override
	public DeliveryZone zone(UUID id) {
		return tx.inTransaction(() -> zones.find(id).orElseThrow(() -> new NotFoundException("Delivery zone", id)));
	}

	@Override
	public Map<UUID, OrderCount> orderCounts() {
		return tx.inTransaction(zones::orderCounts);
	}

	@Override
	public DeliveryZone create(DeliveryZone zone, Actor actor) {
		return tx.inTransaction(() -> {
			zones.lockZones();
			requireNoClash(zone);
			var now = clock.instant();
			var saved = zones.save(zone.saved(null, now, now, actor.userId()), null);
			audit.record(AuditEvent.of("DELIVERY_ZONE_CREATED", "delivery_zone", saved.id(), actor, Map.of(), summary(saved), null));
			return saved;
		});
	}

	@Override
	public DeliveryZone update(DeliveryZone zone, long expectedVersion, Actor actor) {
		return tx.inTransaction(() -> {
			zones.lockZones();
			var before = zones.find(zone.id()).orElseThrow(() -> new NotFoundException("Delivery zone", zone.id()));
			requireNoClash(zone);
			var saved = zones.save(zone.saved(null, before.createdAt(), clock.instant(), actor.userId()), expectedVersion);
			audit.record(AuditEvent.of("DELIVERY_ZONE_CHANGED", "delivery_zone", saved.id(), actor, summary(before), summary(saved), null));
			return saved;
		});
	}

	@Override
	public void delete(UUID id, long expectedVersion, Actor actor) {
		tx.inTransaction(() -> {
			zones.lockZones();
			var before = zones.find(id).orElseThrow(() -> new NotFoundException("Delivery zone", id));
			var used = zones.orderCounts().get(id);
			if (used != null && used.total() > 0) {
				throw new DomainRuleViolation("zone_in_use", "Orders were placed in this zone. Deactivate it instead of deleting it.");
			}
			zones.delete(id, expectedVersion);
			audit.record(AuditEvent.of("DELIVERY_ZONE_DELETED", "delivery_zone", id, actor, summary(before), Map.of(), null));
		});
	}

	/** One place belongs to one live zone, so the fee of an address is never ambiguous; names are unique so staff can tell zones apart. */
	private void requireNoClash(DeliveryZone candidate) {
		var keys = candidate.areas().stream().map(a -> a.key()).toList();
		for (var other : zones.findAll()) {
			if (other.id().equals(candidate.id())) {
				continue;
			}
			if (other.name().equalsIgnoreCase(candidate.name())) {
				throw new DomainRuleViolation("zone_name_taken", "Another zone already has this name");
			}
			if (candidate.status() == ZoneStatus.INACTIVE || other.status() == ZoneStatus.INACTIVE) {
				continue;
			}
			if (other.areas().stream().anyMatch(a -> keys.contains(a.key()))) {
				throw new DomainRuleViolation("zone_area_taken", "A place of this zone is already covered by \"" + other.name() + "\"");
			}
		}
	}

	private static Map<String, Object> summary(DeliveryZone z) {
		var m = new LinkedHashMap<String, Object>();
		m.put("name", z.name());
		m.put("status", z.status().name());
		m.put("areas", z.areas().stream().map(a -> a.key()).toList());
		m.put("rates", z.rates().stream().map(r -> r.fee().toString() + (r.minimumOrder() == null ? "" : " min " + r.minimumOrder())).toList());
		return m;
	}
}
