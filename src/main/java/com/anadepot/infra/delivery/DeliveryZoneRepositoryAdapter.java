package com.anadepot.infra.delivery;

import com.anadepot.core.delivery.model.CoverageArea;
import com.anadepot.core.delivery.model.DeliveryZone;
import com.anadepot.core.delivery.model.ZoneRate;
import com.anadepot.core.delivery.repository.DeliveryZoneRepository;
import com.anadepot.core.reservation.model.ReservationStatus;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.LocalizedText;
import com.anadepot.core.shared.money.Money;
import com.anadepot.infra.persistence.Json;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.DayOfWeek;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
class DeliveryZoneRepositoryAdapter implements DeliveryZoneRepository {

	private final DeliveryZoneJpaRepository jpa;
	@PersistenceContext
	private EntityManager em;

	DeliveryZoneRepositoryAdapter(DeliveryZoneJpaRepository jpa) {
		this.jpa = jpa;
	}

	/** A store has a handful of zones: they are all read to price an address. */
	@Override
	public List<DeliveryZone> findAll() {
		return jpa.findAll().stream().map(DeliveryZoneRepositoryAdapter::toDomain).sorted(Comparator.comparing((DeliveryZone z) -> z.name().toLowerCase()).thenComparing(DeliveryZone::id)).toList();
	}

	@Override
	public Optional<DeliveryZone> find(UUID id) {
		return jpa.findById(id).map(DeliveryZoneRepositoryAdapter::toDomain);
	}

	@Override
	public DeliveryZone save(DeliveryZone zone, Long expectedVersion) {
		DeliveryZoneEntity e;
		if (expectedVersion == null) {
			e = new DeliveryZoneEntity();
			e.id = zone.id();
			e.createdAt = zone.createdAt();
		} else {
			e = jpa.findById(zone.id()).filter(found -> Objects.equals(found.version, expectedVersion)).orElseThrow(DeliveryZoneRepositoryAdapter::conflict);
		}
		e.name = zone.name();
		e.status = zone.status();
		e.minDays = zone.minDays();
		e.maxDays = zone.maxDays();
		e.deliveryDays = zone.deliveryDays().isEmpty() ? null : zone.deliveryDays().stream().sorted().map(Enum::name).collect(Collectors.joining(","));
		e.notes = zone.notes() == null || zone.notes().isEmpty() ? null : Json.write(zone.notes().values());
		e.updatedAt = zone.updatedAt();
		e.updatedBy = zone.updatedBy();
		e.areas.clear();
		int position = 0;
		for (var area : zone.areas()) {
			var a = new DeliveryZoneAreaEntity();
			a.id = UUID.randomUUID();
			a.zone = e;
			a.position = position++;
			a.department = area.department();
			a.communeId = area.communeId();
			a.commune = area.commune();
			a.locality = area.locality();
			e.areas.add(a);
		}
		// one rate per (zone, currency): rows are updated in place, so the unique constraint is never crossed mid-flush
		e.rates.removeIf(r -> zone.rate(r.currency).isEmpty());
		for (var rate : zone.rates()) {
			var r = e.rates.stream().filter(x -> x.currency == rate.fee().currency()).findFirst().orElseGet(() -> {
				var x = new DeliveryZoneRateEntity();
				x.id = UUID.randomUUID();
				x.zone = e;
				x.currency = rate.fee().currency();
				e.rates.add(x);
				return x;
			});
			r.fee = rate.fee().amount();
			r.minimumOrder = rate.minimumOrder() == null ? null : rate.minimumOrder().amount();
		}
		return toDomain(jpa.saveAndFlush(e));
	}

	@Override
	public void delete(UUID id, long expectedVersion) {
		var e = jpa.findById(id).filter(found -> found.version == expectedVersion).orElseThrow(DeliveryZoneRepositoryAdapter::conflict);
		jpa.delete(e);
		jpa.flush();
	}

	@Override
	public void lockZones() {
		// Held until this transaction ends (the same narrow exception to "no native SQL" as the guest phone lock: PostgreSQL advisory locks have no JPQL form).
		em.createNativeQuery("select pg_advisory_xact_lock(hashtextextended('delivery_zones', 0))").getSingleResult();
	}

	@Override
	public Map<UUID, OrderCount> orderCounts() {
		var result = new HashMap<UUID, OrderCount>();
		em.createQuery("select r.deliveryZoneId, r.status, count(r) from ReservationEntity r where r.deliveryZoneId is not null group by r.deliveryZoneId, r.status", Object[].class)
				.getResultList().forEach(row -> {
					long n = (Long) row[2];
					var add = new OrderCount(((ReservationStatus) row[1]).isOpen() ? n : 0, n);
					result.merge((UUID) row[0], add, (a, b) -> new OrderCount(a.open() + b.open(), a.total() + b.total()));
				});
		return result;
	}

	private static DomainRuleViolation conflict() {
		return new DomainRuleViolation("concurrent_update", "This delivery zone was changed by someone else. Reload and try again.");
	}

	@SuppressWarnings("unchecked")
	private static DeliveryZone toDomain(DeliveryZoneEntity e) {
		var areas = e.areas.stream().map(a -> new CoverageArea(a.department, a.communeId, a.commune, a.locality)).toList();
		var rates = e.rates.stream().map(r -> new ZoneRate(Money.of(r.fee, r.currency), r.minimumOrder == null ? null : Money.of(r.minimumOrder, r.currency))).toList();
		var days = e.deliveryDays == null ? java.util.Set.<DayOfWeek>of() : Arrays.stream(e.deliveryDays.split(",")).map(DayOfWeek::valueOf).collect(Collectors.toSet());
		var notes = e.notes == null ? LocalizedText.empty() : new LocalizedText((Map<String, String>) Json.read(e.notes, Map.class));
		return new DeliveryZone(e.id, e.name, e.status, areas, rates, e.minDays, e.maxDays, days, notes, e.version, e.createdAt, e.updatedAt, e.updatedBy);
	}
}
