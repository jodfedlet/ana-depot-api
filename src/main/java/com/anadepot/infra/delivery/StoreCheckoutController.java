package com.anadepot.infra.delivery;

import com.anadepot.core.delivery.model.AddressInput;
import com.anadepot.core.delivery.model.DeliveryAddress;
import com.anadepot.core.delivery.model.DeliveryQuote;
import com.anadepot.core.delivery.model.DeliveryZone;
import com.anadepot.core.delivery.model.HaitiDivisions;
import com.anadepot.core.delivery.model.ZoneStatus;
import com.anadepot.core.delivery.service.DeliveryService;
import com.anadepot.core.reservation.service.CheckoutQuoteService;
import com.anadepot.core.reservation.service.SubmitReservationCommand;
import com.anadepot.core.settings.model.PickupSettings;
import com.anadepot.core.settings.service.StoreSettingsService;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Public checkout reads: where the store delivers and what a cart would cost. Everything is computed by the server; nothing here is stored. */
@RestController
class StoreCheckoutController {

	private static final int MAX_LINES = 50;
	private static final int MAX_QUANTITY = 10_000;

	private final DeliveryService deliveries;
	private final CheckoutQuoteService quotes;
	private final StoreSettingsService settings;
	private final HaitiDivisions divisions;

	StoreCheckoutController(DeliveryService deliveries, CheckoutQuoteService quotes, StoreSettingsService settings, HaitiDivisions divisions) {
		this.divisions = divisions;
		this.deliveries = deliveries;
		this.quotes = quotes;
		this.settings = settings;
	}

	/** {@code communeId}: the commune's dataset identifier (null for an area typed before the dataset). */
	record Area(String department, String communeId, String commune, String locality) {
	}

	record Rate(String currency, String fee, String minimumOrder) {
	}

	/** {@code paused}: covered, but not taking orders for now. */
	record Zone(String name, boolean paused, List<Area> areas, List<Rate> rates, Integer minDays, Integer maxDays, List<DayOfWeek> deliveryDays, Map<String, String> notes) {
	}

	record Delivery(boolean enabled, List<Zone> zones) {
	}

	@GetMapping("/api/v1/store/delivery")
	Delivery delivery() {
		if (!deliveries.open()) {
			return new Delivery(false, List.of());
		}
		return new Delivery(true, deliveries.zones().stream().filter(z -> z.status() != ZoneStatus.INACTIVE).map(StoreCheckoutController::zone).toList());
	}

	record LineRequest(UUID productId, UUID variantId, Integer quantity, String currency) {
	}

	/**
	 * Where to price delivery: {@code country} (ISO 3166-1 alpha-2); in Haiti {@code departmentId}, {@code communeId}, optional {@code sectionId} and {@code locality}; elsewhere
	 * {@code city} (and optional {@code region}, {@code district}, {@code postalCode}). {@code department} (enum name) + {@code commune} (name) is the former Haitian form, still read.
	 */
	record Destination(String country, String departmentId, String communeId, String sectionId, String department, String commune, String locality, String region, String city,
			String district, String postalCode) {

		AddressInput input() {
			return new AddressInput(country, departmentId, communeId, sectionId, department, commune, locality, null, null, null, region, city, district, postalCode, null, null);
		}
	}

	/** {@code delivery} absent = pickup. */
	record QuoteRequest(List<LineRequest> lines, Destination delivery) {
	}

	record Line(UUID productId, UUID variantId, int quantity, String unitPrice, String pricingKind, String lineTotal) {
	}

	/** {@code status}: AVAILABLE, DISABLED, OUTSIDE_AREA, ZONE_PAUSED, CURRENCY_NOT_SERVED or BELOW_MINIMUM. */
	record DeliveryAnswer(String status, String zoneName, String fee, String minimumOrder, Integer minDays, Integer maxDays) {
	}

	record QuoteResponse(String currency, List<Line> lines, String subtotal, DeliveryAnswer delivery, String total, List<String> paymentMethods, boolean pickupAvailable) {
	}

	@PostMapping("/api/v1/store/checkout-quote")
	QuoteResponse quote(@RequestBody(required = false) QuoteRequest body) {
		var issues = new ArrayList<FieldIssue>();
		var lines = new ArrayList<SubmitReservationCommand.Line>();
		if (body == null || body.lines() == null || body.lines().isEmpty()) {
			issues.add(new FieldIssue("lines", "cart_empty"));
		} else if (body.lines().size() > MAX_LINES) {
			issues.add(new FieldIssue("lines", "too_many_lines"));
		} else {
			for (int i = 0; i < body.lines().size(); i++) {
				var l = body.lines().get(i);
				var at = "lines[" + i + "]";
				if (l == null || l.productId() == null || l.quantity() == null || l.quantity() < 1 || l.quantity() > MAX_QUANTITY) {
					issues.add(new FieldIssue(at, "invalid"));
					continue;
				}
				try {
					lines.add(new SubmitReservationCommand.Line(l.productId(), l.variantId(), l.quantity(), SupportedCurrency.parse(l.currency() == null ? "" : l.currency())));
				} catch (DomainRuleViolation e) {
					issues.add(new FieldIssue(at + ".currency", "currency_invalid"));
				}
			}
		}
		DeliveryAddress destination = null;
		if (body != null && body.delivery() != null) {
			destination = body.delivery().input().resolve(divisions, "delivery", AddressInput.Purpose.QUOTE, issues);
		}
		if (!issues.isEmpty()) {
			throw new FieldValidationException(issues);
		}
		var quote = quotes.quote(lines, destination);
		return new QuoteResponse(quote.subtotal().currency().name(),
				quote.lines().stream().map(l -> new Line(l.productId(), l.variantId(), l.quantity(), text(l.unitPrice()), l.pricingKind().name(), text(l.lineTotal()))).toList(),
				text(quote.subtotal()), answer(quote.delivery()), text(quote.total()), quote.paymentMethods().stream().map(Enum::name).toList(),
				settings.getPickup().availability() == PickupSettings.Availability.AVAILABLE);
	}

	private static DeliveryAnswer answer(DeliveryQuote q) {
		if (q == null) {
			return null;
		}
		var zone = q.zone();
		var rate = q.rate();
		boolean priced = q.available() || q.status() == DeliveryQuote.Status.BELOW_MINIMUM;
		return new DeliveryAnswer(q.status().name(), zone == null ? null : zone.name(), priced ? text(rate.fee()) : null, priced ? text(rate.minimumOrder()) : null,
				zone == null ? null : zone.minDays(), zone == null ? null : zone.maxDays());
	}

	private static Zone zone(DeliveryZone z) {
		return new Zone(z.name(), z.status() == ZoneStatus.PAUSED, z.areas().stream().map(a -> new Area(a.department().name(), a.communeId(), a.commune(), a.locality())).toList(),
				z.rates().stream().map(r -> new Rate(r.fee().currency().name(), text(r.fee()), text(r.minimumOrder()))).toList(), z.minDays(), z.maxDays(),
				z.deliveryDays().stream().sorted().toList(), z.notes() == null ? Map.of() : z.notes().values());
	}

	private static String text(Money m) {
		return m == null ? null : m.amount().toPlainString();
	}
}
