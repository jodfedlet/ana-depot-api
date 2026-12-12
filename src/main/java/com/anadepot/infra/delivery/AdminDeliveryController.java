package com.anadepot.infra.delivery;

import com.anadepot.core.delivery.model.CoverageArea;
import com.anadepot.core.delivery.model.DeliveryZone;
import com.anadepot.core.delivery.model.HaitiDepartment;
import com.anadepot.core.delivery.model.HaitiDivisions;
import com.anadepot.core.delivery.model.ZoneRate;
import com.anadepot.core.delivery.model.ZoneStatus;
import com.anadepot.core.delivery.repository.DeliveryZoneRepository.OrderCount;
import com.anadepot.core.delivery.service.DeliveryService;
import com.anadepot.core.settings.service.CheckoutSettingsService;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.core.shared.LocalizedText;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import com.anadepot.infra.security.Actors;
import com.anadepot.infra.web.QueryParams;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Staff management of delivery zones. Parsing and shaping only: the rules are in {@code DeliveryService}. */
@RestController
@RequestMapping("/api/v1/admin/delivery/zones")
class AdminDeliveryController {

	private final DeliveryService deliveries;
	private final CheckoutSettingsService settings;

	private final HaitiDivisions divisions;

	AdminDeliveryController(DeliveryService deliveries, CheckoutSettingsService settings, HaitiDivisions divisions) {
		this.divisions = divisions;
		this.deliveries = deliveries;
		this.settings = settings;
	}

	/** {@code communeId}: the commune's identifier in the administrative dataset (preferred); {@code commune} alone is looked up by name in the department. */
	record Area(String department, String communeId, String commune, String locality) {
	}

	record Rate(String currency, String fee, String minimumOrder) {
	}

	/** {@code version} is required to replace a zone (409 {@code concurrent_update} when it moved on). */
	record ZoneRequest(String name, String status, List<Area> areas, List<Rate> rates, Integer minDays, Integer maxDays, List<String> deliveryDays, Map<String, String> notes, Long version) {
	}

	record ZoneView(UUID id, String name, String status, List<Area> areas, List<Rate> rates, Integer minDays, Integer maxDays, List<DayOfWeek> deliveryDays, Map<String, String> notes,
			long version, Instant createdAt, Instant updatedAt, long openOrders, long totalOrders) {
	}

	record Zones(boolean deliveryEnabled, List<ZoneView> zones) {
	}

	@GetMapping
	Zones list() {
		var counts = deliveries.orderCounts();
		return new Zones(settings.get().deliveryEnabled(), deliveries.zones().stream().map(z -> view(z, counts.get(z.id()))).toList());
	}

	@GetMapping("/{id}")
	ZoneView get(@PathVariable UUID id) {
		return view(deliveries.zone(id), deliveries.orderCounts().get(id));
	}

	@PostMapping
	ResponseEntity<ZoneView> create(@RequestBody ZoneRequest body, Authentication authentication) {
		return ResponseEntity.status(HttpStatus.CREATED).body(view(deliveries.create(zone(UUID.randomUUID(), body), Actors.staff(authentication)), null));
	}

	@PutMapping("/{id}")
	ZoneView update(@PathVariable UUID id, @RequestBody ZoneRequest body, Authentication authentication) {
		var zone = zone(id, body);
		if (body.version() == null) {
			throw new FieldValidationException(List.of(new FieldIssue("version", "required")));
		}
		return view(deliveries.update(zone, body.version(), Actors.staff(authentication)), deliveries.orderCounts().get(id));
	}

	@DeleteMapping("/{id}")
	ResponseEntity<Void> delete(@PathVariable UUID id, @RequestParam long version, Authentication authentication) {
		deliveries.delete(id, version, Actors.staff(authentication));
		return ResponseEntity.noContent().build();
	}

	private DeliveryZone zone(UUID id, ZoneRequest body) {
		if (body == null) {
			throw new FieldValidationException(List.of(new FieldIssue("body", "required")));
		}
		var issues = new ArrayList<FieldIssue>();
		if (body.name() == null || body.name().isBlank()) {
			issues.add(new FieldIssue("name", "required"));
		} else if (body.name().strip().length() > 80) {
			issues.add(new FieldIssue("name", "too_long"));
		}
		var areas = new ArrayList<CoverageArea>();
		var requested = body.areas() == null ? List.<Area>of() : body.areas();
		if (requested.isEmpty()) {
			issues.add(new FieldIssue("areas", "required"));
		} else if (requested.size() > DeliveryZone.MAX_AREAS) {
			issues.add(new FieldIssue("areas", "too_many"));
		}
		for (int i = 0; i < Math.min(requested.size(), DeliveryZone.MAX_AREAS); i++) {
			var a = requested.get(i);
			var at = "areas[" + i + "].";
			HaitiDepartment department = null;
			try {
				department = HaitiDepartment.valueOf(a == null || a.department() == null ? "" : a.department().strip());
			} catch (IllegalArgumentException e) {
				issues.add(new FieldIssue(at + "department", "invalid"));
			}
			boolean hasCommune = a != null && (has(a.communeId()) || has(a.commune()));
			if (a != null && has(a.locality()) && !hasCommune) {
				issues.add(new FieldIssue(at + "communeId", "required"));
			} else if (a != null && (a.commune() != null && a.commune().length() > 80 || a.locality() != null && a.locality().length() > 80)) {
				issues.add(new FieldIssue(at + "commune", "too_long"));
			} else if (department != null && !hasCommune) {
				areas.add(new CoverageArea(department, null, null));
			} else if (department != null) {
				// the commune is the dataset's, of THIS department: by identifier, or by name for clients written before the dataset
				var depId = department.datasetId();
				var commune = has(a.communeId()) ? divisions.commune(a.communeId().strip()).filter(c -> c.departmentId().equals(depId)) : divisions.communeNamed(depId, a.commune());
				if (commune.isEmpty()) {
					issues.add(new FieldIssue(at + (has(a.communeId()) ? "communeId" : "commune"), has(a.communeId()) && divisions.commune(a.communeId().strip()).isPresent() ? "not_in_department" : "invalid"));
				} else {
					areas.add(new CoverageArea(department, commune.get().id(), commune.get().name(), a.locality()));
				}
			}
		}
		var rates = new ArrayList<ZoneRate>();
		if (body.rates() == null || body.rates().isEmpty()) {
			issues.add(new FieldIssue("rates", "required"));
		} else {
			for (int i = 0; i < body.rates().size(); i++) {
				var r = body.rates().get(i);
				var at = "rates[" + i + "].";
				var currency = r == null ? null : QueryParams.enumOf(SupportedCurrency.class, r.currency(), at + "currency");
				if (currency == null) {
					issues.add(new FieldIssue(at + "currency", "required"));
					continue;
				}
				var fee = money(at + "fee", r.fee(), currency, true, issues);
				var minimum = money(at + "minimumOrder", r.minimumOrder(), currency, false, issues);
				if (fee != null) {
					rates.add(new ZoneRate(fee, minimum == null || minimum.isZero() ? null : minimum));
				}
			}
		}
		var days = new LinkedHashSet<DayOfWeek>();
		for (var d : body.deliveryDays() == null ? List.<String>of() : body.deliveryDays()) {
			days.add(QueryParams.enumOf(DayOfWeek.class, d, "deliveryDays"));
		}
		days.remove(null);
		if (body.notes() != null && body.notes().values().stream().anyMatch(v -> v != null && v.length() > 500)) {
			issues.add(new FieldIssue("notes", "too_long"));
		}
		var status = QueryParams.enumOf(ZoneStatus.class, body.status(), "status");
		if (status == null) {
			issues.add(new FieldIssue("status", "required"));
		}
		if (!issues.isEmpty()) {
			throw new FieldValidationException(issues);
		}
		return new DeliveryZone(id, body.name(), status, areas, rates, body.minDays(), body.maxDays(), days, new LocalizedText(body.notes()), null, null, null, null);
	}

	private static Money money(String field, String value, SupportedCurrency currency, boolean required, List<FieldIssue> issues) {
		if (value == null || value.isBlank()) {
			if (required) {
				issues.add(new FieldIssue(field, "required"));
			}
			return null;
		}
		if (!value.strip().matches("[0-9]{1,12}(\\.[0-9]{1,2})?")) {
			issues.add(new FieldIssue(field, "invalid"));
			return null;
		}
		return Money.of(value.strip(), currency);
	}

	private static ZoneView view(DeliveryZone z, OrderCount count) {
		return new ZoneView(z.id(), z.name(), z.status().name(), z.areas().stream().map(a -> new Area(a.department().name(), a.communeId(), a.commune(), a.locality())).toList(),
				z.rates().stream().map(r -> new Rate(r.fee().currency().name(), r.fee().amount().toPlainString(), r.minimumOrder() == null ? null : r.minimumOrder().amount().toPlainString())).toList(),
				z.minDays(), z.maxDays(), z.deliveryDays().stream().sorted().toList(), z.notes() == null ? Map.of() : z.notes().values(), z.version(), z.createdAt(), z.updatedAt(),
				count == null ? 0 : count.open(), count == null ? 0 : count.total());
	}

	private static boolean has(String s) {
		return s != null && !s.isBlank();
	}
}
