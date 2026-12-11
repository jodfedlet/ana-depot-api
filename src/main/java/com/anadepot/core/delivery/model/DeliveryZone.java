package com.anadepot.core.delivery.model;

import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.LocalizedText;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** A delivery service area the store configured: where it goes, what it costs per currency, how long it takes and whether it takes orders. */
public record DeliveryZone(UUID id, String name, ZoneStatus status, List<CoverageArea> areas, List<ZoneRate> rates, Integer minDays, Integer maxDays, Set<DayOfWeek> deliveryDays,
		LocalizedText notes, Long version, Instant createdAt, Instant updatedAt, UUID updatedBy) {

	public static final int MAX_AREAS = 200;

	public DeliveryZone {
		if (name == null || name.isBlank() || name.strip().length() > 80) {
			throw new DomainRuleViolation("zone_name_invalid", "A zone needs a name of 1 to 80 characters");
		}
		name = name.strip();
		if (status == null) {
			throw new DomainRuleViolation("zone_status_invalid", "A zone is active, paused or inactive");
		}
		areas = areas == null ? List.of() : List.copyOf(areas);
		rates = rates == null ? List.of() : List.copyOf(rates);
		deliveryDays = deliveryDays == null ? Set.of() : Set.copyOf(deliveryDays);
		if (areas.isEmpty() || areas.size() > MAX_AREAS) {
			throw new DomainRuleViolation("zone_coverage_required", "A zone covers 1 to " + MAX_AREAS + " places");
		}
		var seen = new HashSet<String>();
		if (!areas.stream().allMatch(a -> seen.add(a.key()))) {
			throw new DomainRuleViolation("zone_area_duplicate", "The same place is listed twice");
		}
		if (rates.isEmpty()) {
			throw new DomainRuleViolation("zone_rate_required", "A zone needs a delivery fee in at least one currency");
		}
		var currencies = new HashSet<SupportedCurrency>();
		if (!rates.stream().allMatch(r -> currencies.add(r.fee().currency()))) {
			throw new DomainRuleViolation("rate_invalid", "One fee per currency");
		}
		if (minDays != null && (minDays < 0 || minDays > 60) || maxDays != null && (maxDays < 0 || maxDays > 60) || minDays != null && maxDays != null && minDays > maxDays) {
			throw new DomainRuleViolation("zone_delay_invalid", "The delivery time is 0 to 60 days, the shortest first");
		}
	}

	public Optional<ZoneRate> rate(SupportedCurrency currency) {
		return rates.stream().filter(r -> r.fee().currency() == currency).findFirst();
	}

	/** How specifically this zone covers the address (0 = not at all). */
	public int match(DeliveryAddress address) {
		return areas.stream().mapToInt(a -> a.match(address)).max().orElse(0);
	}

	public DeliveryZone saved(Long version, Instant createdAt, Instant updatedAt, UUID updatedBy) {
		return new DeliveryZone(id, name, status, areas, rates, minDays, maxDays, deliveryDays, notes, version, createdAt, updatedAt, updatedBy);
	}
}
