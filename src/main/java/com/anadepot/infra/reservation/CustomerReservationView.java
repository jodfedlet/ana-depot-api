package com.anadepot.infra.reservation;

import com.anadepot.core.reservation.model.NoteVisibility;
import com.anadepot.core.reservation.model.PaymentStatus;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.reservation.model.ReservationLine;
import com.anadepot.core.reservation.model.ReservationStatus;
import com.anadepot.core.shared.ActorKind;
import com.anadepot.core.shared.money.Money;
import com.anadepot.infra.persistence.Json;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * WHAT A CUSTOMER MAY SEE of a reservation. A separate type from the domain object on purpose: it has no field for internal notes,
 * staff identities, actor user ids, ledger entries, payment references or staff-written rejection/cancellation text, so a controller
 * cannot leak them by accident. Money is a decimal string with its currency; there is no combined total across currencies.
 */
public record CustomerReservationView(UUID id, String reference, String status, String paymentStatus, String locale, Instant createdAt, Instant readyAt,
		Instant expiresAt, Contact contact, List<Line> lines, List<Amount> totals, List<Balance> balances, Map<String, Object> pickup,
		boolean canCancel, List<Event> events, List<PaymentLine> payments, ManualPaymentSummary manualPayment,
		Fulfillment fulfillment, String paymentMethod, List<Amount> itemsSubtotal, boolean canPayOnline, boolean canChangePayment) {

	/** How and where the customer receives the order. {@code delivery} is null for a pickup order, and the view's {@code pickup} is null for a delivery order. */
	public record Fulfillment(String method, String status, Delivery delivery) {
	}

	/**
	 * The delivery promised when the order was placed. {@code dispatchedAt}: set while the order is out for delivery and after it was delivered. {@code address} is the full
	 * structured address; {@code department} (Haitian department enum name, null outside Haiti), {@code commune} (or the city outside Haiti), {@code locality}, {@code street} and
	 * {@code directions} are kept for clients written before it.
	 */
	public record Delivery(String zoneName, String currency, String fee, String department, String commune, String locality, String street, String directions, Integer minDays,
			Integer maxDays, Instant dispatchedAt, DeliveryAddressView address) {

		/** Personal data: never printed. */
		@Override
		public String toString() {
			return "Delivery[redacted]";
		}
	}

	public record Contact(String firstName, String lastName, String dialCode, String phone, String email) {

		/** Personal data: never printed (a stray log statement or DEBUG logging must not leak it). */
		@Override
		public String toString() {
			return "Contact[redacted]";
		}
	}

	public record Amount(String currency, String amount) {
	}

	/**
	 * One payment of the reservation as the customer may see it: how much, in which currency, how it was paid and when. No staff identity, no reference, no note.
	 * {@code reversed}: a staff correction took it back (the balances above already reflect it).
	 */
	public record PaymentLine(String currency, String amount, String method, Instant receivedAt, boolean reversed) {
	}

	/** The MonCash / NatCash payment of this reservation in one line (null for a reservation-only order); the full instructions come from the manual-payment endpoint. */
	public record ManualPaymentSummary(String method, String status, String amount, String currency) {
	}

	public record Balance(String currency, String total, String paid, String due) {
	}

	public record Line(UUID productId, UUID variantId, String name, String sku, String variantLabel, String unit, int quantity, String currency,
			String unitPrice, String pricingKind, Integer tierMinQuantity, String lineTotal) {
	}

	/**
	 * {@code type}: SUBMITTED, ACCEPTED, PREPARING, REJECTED, READY_FOR_PICKUP, OUT_FOR_DELIVERY, DELIVERY_FAILED, COLLECTED, CANCELLED, EXPIRED, NOTE. For a delivery order
	 * READY_FOR_PICKUP means "packed" and COLLECTED means "delivered".
	 */
	public record Event(String type, Instant at, String note, String rejectReason, String cancelledBy) {
	}

	/** Without the payment list (a reservation that was just created has none; list pages do not load one per row). */
	public static CustomerReservationView of(Reservation r) {
		return of(r, List.of());
	}

	public static CustomerReservationView of(Reservation r, List<PaymentLine> payments) {
		var lines = r.lines().stream().map(CustomerReservationView::line).toList();
		var totals = r.totals().amounts().stream().sorted(Comparator.comparing(m -> m.currency().name())).map(CustomerReservationView::amount).toList();
		var balances = r.balances().values().stream()
				.map(b -> new Balance(b.total().currency().name(), b.total().amount().toPlainString(), b.paid().amount().toPlainString(), b.due().amount().toPlainString())).toList();
		var contact = new Contact(r.contact().firstName(), r.contact().lastName(), r.contact().dialCode(), r.contact().phone(), r.contact().email());
		// D7 (owner-approved): the BACKEND says whether the customer may still cancel online (pending review or confirmed); the screen never guesses
		return new CustomerReservationView(r.id(), r.reference(), r.status().name(), r.paymentStatus().name(), r.locale(), r.createdAt(), r.readyAt(), r.expiresAt(),
				contact, lines, totals, balances, r.delivery() == null ? Json.readMap(r.pickupSnapshotJson()) : null, r.customerMayCancel(), events(r), List.copyOf(payments), null,
				fulfillment(r), r.paymentMethod() == null ? null : r.paymentMethod().name(),
				r.itemsSubtotal().amounts().stream().map(CustomerReservationView::amount).toList(),
				r.acceptsOnlinePayment() && r.paymentStatus() != PaymentStatus.PAID, r.mayChangePaymentMethod());
	}

	public CustomerReservationView withManualPayment(ManualPaymentSummary summary) {
		// a receipt waiting for the store (or confirmed) fixes the method: the customer cannot switch away from money already sent
		var receiptPending = summary != null && java.util.Set.of("RECEIPT_SUBMITTED", "UNDER_REVIEW", "CONFIRMED").contains(summary.status());
		return new CustomerReservationView(id, reference, status, paymentStatus, locale, createdAt, readyAt, expiresAt, contact, lines, totals, balances, pickup, canCancel, events, payments, summary,
				fulfillment, paymentMethod, itemsSubtotal, canPayOnline, canChangePayment && !receiptPending);
	}

	private static Fulfillment fulfillment(Reservation r) {
		var d = r.delivery();
		var delivery = d == null ? null : new Delivery(d.zoneName(), d.fee().currency().name(), d.fee().amount().toPlainString(), d.address().department() == null ? null : d.address().department().name(),
				d.address().commune(), d.address().locality(), d.address().street(), d.address().directions(), d.minDays(), d.maxDays(), r.dispatchedAt(), DeliveryAddressView.of(d.address()));
		return new Fulfillment(r.fulfillmentMethod().name(), r.fulfillmentStatus().name(), delivery);
	}

	private static Amount amount(Money m) {
		return new Amount(m.currency().name(), m.amount().toPlainString());
	}

	private static Line line(ReservationLine l) {
		return new Line(l.productId(), l.variantId(), l.productName(), l.productSku(), l.variantLabel(), l.unit().name(), l.quantity(), l.unitPrice().currency().name(),
				l.unitPrice().amount().toPlainString(), l.pricingKind().name(), l.tierMinQuantity(), l.lineTotal().amount().toPlainString());
	}

	/** Status changes (no actor, no free-form staff text) plus the notes the staff marked as customer-visible. */
	private static List<Event> events(Reservation r) {
		var events = new ArrayList<Event>();
		for (var h : r.history()) {
			var type = h.from() == h.to() ? h.reasonCode() : switch (h.to()) {
				case PENDING_REVIEW -> "SUBMITTED";
				case CONFIRMED -> "ACCEPTED";
				case PREPARING -> "PREPARING";
				case REJECTED -> "REJECTED";
				case READY_FOR_PICKUP -> "READY_FOR_PICKUP";
				case COLLECTED -> "COLLECTED";
				case CANCELLED -> "CANCELLED";
				case EXPIRED -> "EXPIRED";
			};
			String rejectReason = h.to() == ReservationStatus.REJECTED ? h.reasonCode() : null;
			String cancelledBy = h.to() == ReservationStatus.CANCELLED ? (h.actor().kind() == ActorKind.CUSTOMER ? "CUSTOMER" : "STORE") : null;
			events.add(new Event(type, h.at(), null, rejectReason, cancelledBy));
		}
		for (var n : r.notes()) {
			if (n.visibility() == NoteVisibility.CUSTOMER_VISIBLE) {
				events.add(new Event("NOTE", n.at(), n.body(), null, null));
			}
		}
		events.sort(Comparator.comparing(Event::at));
		return events;
	}
}
