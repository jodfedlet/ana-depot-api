package com.anadepot.core.reservation.model;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.money.CurrencyTotals;
import com.anadepot.core.shared.money.Money;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * A customer's ORDER (the code keeps its historical name): goods bought online, received by pickup at the store or by home delivery.
 *
 * <pre>
 * PENDING_REVIEW --accept--> CONFIRMED --startPreparing--> PREPARING --markReady--> READY_FOR_PICKUP --collect--> COLLECTED
 * (PREPARING is an optional step: a confirmed order may also go straight to ready.)
 *      | reject (reason)                                  (needs EVERY currency paid)
 *      +----------- cancel (reason) from any open status -------------> CANCELLED
 *                   expire (system, from CONFIRMED/READY; timing is NOT decided) -> EXPIRED
 * </pre>
 * Fulfillment is separate from the order status and from payment ({@link #fulfillmentStatus}). A delivery order is "ready" when it is packed; it is then dispatched (out for delivery)
 * and finally collected, which for a delivery means delivered. Goods never leave on delivery unpaid unless the customer chose cash on delivery.
 * Totals and balances are per currency ({@link CurrencyTotals}); the total of a delivery order includes its fee, in the same currency. Payment status is derived.
 * Open statuses hold stock; leaving them by reject/cancel/expire releases it, collecting hands it over.
 * Not modelled (undecided): who may do what (roles), the hold period, the customer-cancellation policy.
 */
public final class Reservation {

	private final UUID id;
	private final String reference;
	private final String locale;
	private final Contact contact;
	private final UUID customerId;
	private final List<ReservationLine> lines;
	private final CurrencyTotals totals;
	private final String pickupSnapshotJson;
	private final Instant createdAt;
	private ReservationStatus status;
	private CurrencyTotals paid;
	private Instant readyAt;
	private Instant expiresAt;
	private String termsVersion;
	private Instant termsAcceptedAt;
	private final List<StatusChange> history;
	private final List<ReservationNote> notes;
	private final DeliveryDetails delivery;
	private PaymentMethod paymentMethod;
	private Instant dispatchedAt;

	/** A pickup order without a recorded payment choice. */
	public Reservation(UUID id, String reference, String locale, Contact contact, UUID customerId, List<ReservationLine> lines,
			CurrencyTotals totals, CurrencyTotals paid, String pickupSnapshotJson, Instant createdAt, ReservationStatus status,
			Instant readyAt, Instant expiresAt, List<StatusChange> history, List<ReservationNote> notes) {
		this(id, reference, locale, contact, customerId, lines, totals, paid, pickupSnapshotJson, createdAt, status, readyAt, expiresAt, history, notes, null, null, null);
	}

	public Reservation(UUID id, String reference, String locale, Contact contact, UUID customerId, List<ReservationLine> lines,
			CurrencyTotals totals, CurrencyTotals paid, String pickupSnapshotJson, Instant createdAt, ReservationStatus status,
			Instant readyAt, Instant expiresAt, List<StatusChange> history, List<ReservationNote> notes, DeliveryDetails delivery, PaymentMethod paymentMethod, Instant dispatchedAt) {
		if (lines.isEmpty()) {
			throw new DomainRuleViolation("cart_empty", "A reservation needs at least one line");
		}
		if (delivery == null && (pickupSnapshotJson == null || pickupSnapshotJson.isBlank())) {
			throw new DomainRuleViolation("pickup_required", "Pickup information must be snapshotted on the reservation");
		}
		var expected = totalOf(lines, delivery);
		if (!expected.equals(totals)) {
			throw new DomainRuleViolation("totals_mismatch", "Order totals must equal the per-currency sum of the lines and the delivery fee");
		}
		this.id = id;
		this.reference = reference;
		this.locale = locale;
		this.contact = contact;
		this.customerId = customerId;
		this.lines = List.copyOf(lines);
		this.totals = totals;
		this.paid = paid;
		this.pickupSnapshotJson = pickupSnapshotJson;
		this.createdAt = createdAt;
		this.status = status;
		this.readyAt = readyAt;
		this.expiresAt = expiresAt;
		this.history = new ArrayList<>(history);
		this.notes = new ArrayList<>(notes);
		this.delivery = delivery;
		this.paymentMethod = paymentMethod;
		this.dispatchedAt = dispatchedAt;
	}

	private static CurrencyTotals totalOf(List<ReservationLine> lines, DeliveryDetails delivery) {
		var items = CurrencyTotals.sum(lines.stream().map(ReservationLine::lineTotal).toList());
		if (delivery == null) {
			return items;
		}
		if (!items.has(delivery.fee().currency())) {
			throw new DomainRuleViolation("currency_invalid", "The delivery fee must be in the currency of the order");
		}
		return items.plus(delivery.fee());
	}

	/** A new reservation: always PENDING_REVIEW and unpaid, whatever the caller says. */
	public static Reservation submit(UUID id, String reference, String locale, Contact contact, UUID customerId,
			List<ReservationLine> lines, String pickupSnapshotJson, Instant now) {
		return submit(id, reference, locale, contact, customerId, lines, pickupSnapshotJson, now, null, null);
	}

	/** A new order; {@code delivery} null = pickup at the store. */
	public static Reservation submit(UUID id, String reference, String locale, Contact contact, UUID customerId,
			List<ReservationLine> lines, String pickupSnapshotJson, Instant now, DeliveryDetails delivery, PaymentMethod paymentMethod) {
		var created = new StatusChange(null, ReservationStatus.PENDING_REVIEW, null, null, now, Actor.guest());
		return new Reservation(id, reference, locale, contact, customerId, lines, totalOf(lines, delivery), CurrencyTotals.empty(), delivery == null ? pickupSnapshotJson : "{}", now,
				ReservationStatus.PENDING_REVIEW, null, null, List.of(created), List.of(), delivery, paymentMethod, null);
	}

	/** Records that the customer accepted the terms at {@code at}; {@code version} is the configured terms version (null when none is configured). Set once, at submission. */
	public void acknowledgeTerms(String version, Instant at) {
		this.termsVersion = version == null || version.isBlank() ? null : version.strip();
		this.termsAcceptedAt = at;
	}

	/** Restores what was persisted (adapter only). */
	public void restoreTerms(String version, Instant at) {
		this.termsVersion = version;
		this.termsAcceptedAt = at;
	}

	public String termsVersion() { return termsVersion; }
	public Instant termsAcceptedAt() { return termsAcceptedAt; }

	// ---- lifecycle -------------------------------------------------------------------------------------------

	public void accept(Actor actor, Instant now) {
		require(status == ReservationStatus.PENDING_REVIEW, "Only a pending reservation can be accepted");
		move(ReservationStatus.CONFIRMED, null, null, now, actor);
	}

	public void reject(Actor actor, Instant now, RejectReason reason, String note) {
		require(status == ReservationStatus.PENDING_REVIEW, "Only a pending reservation can be rejected");
		if (reason == null) {
			throw new DomainRuleViolation("reason_required", "A rejection needs a reason");
		}
		if (reason == RejectReason.OTHER && (note == null || note.isBlank())) {
			throw new DomainRuleViolation("explanation_required", "Rejecting for 'other' needs an explanation");
		}
		move(ReservationStatus.REJECTED, reason.name(), note, now, actor);
	}

	/** {@code expiresAt}: the pickup deadline (set by the service from the hold policy, D6), after which the system expires the reservation. */
	/** The store has started to prepare the order. From here the customer can no longer cancel online (D7). */
	public void startPreparing(Actor actor, Instant now) {
		require(status == ReservationStatus.CONFIRMED, "Only a confirmed reservation can start being prepared");
		move(ReservationStatus.PREPARING, null, null, now, actor);
	}

	public void markReady(Actor actor, Instant now, Instant expiresAt) {
		require(status == ReservationStatus.CONFIRMED || status == ReservationStatus.PREPARING, "Only a confirmed or preparing reservation can be marked ready");
		this.readyAt = now;
		this.expiresAt = delivery == null ? expiresAt : null;   // a delivery order is brought to the customer: there is no pickup deadline
		move(ReservationStatus.READY_FOR_PICKUP, null, null, now, actor);
	}

	/** The packed delivery order leaves with the driver. Unpaid goods leave only when the customer chose to pay the driver. */
	public void dispatch(Actor actor, Instant now) {
		require(delivery != null, "Only a delivery order can be sent out for delivery");
		require(status == ReservationStatus.READY_FOR_PICKUP, "Only a prepared order can be sent out for delivery");
		require(dispatchedAt == null, "This order is already out for delivery");
		if (paymentStatus() != PaymentStatus.PAID && paymentMethod != PaymentMethod.CASH_ON_DELIVERY) {
			throw new DomainRuleViolation("payment_required", "The order must be paid before it leaves, unless the customer pays on delivery");
		}
		this.dispatchedAt = now;
		history.add(new StatusChange(status, status, "OUT_FOR_DELIVERY", null, now, actor));
	}

	/** The driver could not hand the order over: it is back at the store, ready to be sent again or cancelled. */
	public void deliveryFailed(Actor actor, Instant now, String reason) {
		require(dispatchedAt != null && status == ReservationStatus.READY_FOR_PICKUP, "Only an order out for delivery can fail to be delivered");
		if (reason == null || reason.isBlank()) {
			throw new DomainRuleViolation("reason_required", "Say why the delivery failed");
		}
		this.dispatchedAt = null;
		history.add(new StatusChange(status, status, "DELIVERY_FAILED", reason.strip(), now, actor));
	}

	/** The customer has the goods: collected at the store, or delivered. */
	public void collect(Actor actor, Instant now) {
		require(status == ReservationStatus.READY_FOR_PICKUP, "Only a ready reservation can be collected");
		require(delivery == null || dispatchedAt != null, "A delivery order is marked delivered only after it was sent out");
		if (paymentStatus() != PaymentStatus.PAID) {
			throw new DomainRuleViolation("payment_required", "Every currency must be paid before collection");
		}
		move(ReservationStatus.COLLECTED, null, null, now, actor);
	}

	public void cancel(Actor actor, Instant now, String reason) {
		require(status.isOpen(), "Only an open reservation can be cancelled");
		if (reason == null || reason.isBlank()) {
			throw new DomainRuleViolation("reason_required", "A cancellation needs a reason");
		}
		move(ReservationStatus.CANCELLED, "CANCELLED", reason.strip(), now, actor);
	}

	/** D7 (owner-approved): a customer may cancel while the store has not yet prepared the order (pending review or confirmed), giving a reason. After that they contact the store. */
	public boolean customerMayCancel() {
		return status == ReservationStatus.PENDING_REVIEW || status == ReservationStatus.CONFIRMED;
	}

	public void cancelByCustomer(Actor actor, Instant now, String reason) {
		if (!customerMayCancel()) {
			throw new DomainRuleViolation("cancellation_not_allowed", "A reservation can be cancelled online until the store starts preparing it. Please contact the store.");
		}
		if (reason == null || reason.isBlank()) {
			throw new DomainRuleViolation("reason_required", "A cancellation needs a reason");
		}
		move(ReservationStatus.CANCELLED, "CUSTOMER_REQUEST", reason.strip(), now, actor);
	}

	public void expire(Actor actor, Instant now) {
		require(status.isOpen(), "Only an open reservation can expire");
		move(ReservationStatus.EXPIRED, "EXPIRED", null, now, actor);
	}

	public void addNote(NoteVisibility visibility, String body, Actor author, Instant now) {
		if (body == null || body.isBlank()) {
			throw new DomainRuleViolation("note_empty", "A note cannot be empty");
		}
		notes.add(new ReservationNote(UUID.randomUUID(), visibility, body.strip(), now, author));
	}

	// ---- fulfillment and payment choice ----------------------------------------------------------------------

	public FulfillmentMethod fulfillmentMethod() {
		return delivery == null ? FulfillmentMethod.PICKUP : FulfillmentMethod.DELIVERY;
	}

	public FulfillmentStatus fulfillmentStatus() {
		return switch (status) {
			case PENDING_REVIEW, CONFIRMED -> FulfillmentStatus.NOT_STARTED;
			case PREPARING -> FulfillmentStatus.PREPARING;
			case READY_FOR_PICKUP -> delivery == null ? FulfillmentStatus.READY_FOR_PICKUP : dispatchedAt == null ? FulfillmentStatus.READY_FOR_DISPATCH : FulfillmentStatus.OUT_FOR_DELIVERY;
			case COLLECTED -> delivery == null ? FulfillmentStatus.PICKED_UP : FulfillmentStatus.DELIVERED;
			case REJECTED, CANCELLED, EXPIRED -> FulfillmentStatus.CANCELLED;
		};
	}

	/** Online payment is open once the order is ready, and from the moment of ordering for a customer who chose to pay online. */
	public boolean acceptsOnlinePayment() {
		return status == ReservationStatus.READY_FOR_PICKUP || paymentMethod == PaymentMethod.STRIPE_CHECKOUT && status.isOpen();
	}

	/** The customer may choose another way to pay while the order is open and no money has been recorded. */
	public boolean mayChangePaymentMethod() {
		return status.isOpen() && paymentStatus() == PaymentStatus.UNPAID;
	}

	public void changePaymentMethod(PaymentMethod method) {
		if (!mayChangePaymentMethod()) {
			throw new DomainRuleViolation("invalid_status", "The payment method of this order can no longer be changed");
		}
		this.paymentMethod = method;
	}

	/** The goods without the delivery fee. */
	public CurrencyTotals itemsSubtotal() {
		return CurrencyTotals.sum(lines.stream().map(ReservationLine::lineTotal).toList());
	}

	// ---- money -----------------------------------------------------------------------------------------------

	/** One balance per currency of this reservation: total, paid (from the ledger) and due. */
	public Map<SupportedCurrency, Balance> balances() {
		var result = new TreeMap<SupportedCurrency, Balance>();
		for (var total : totals.amounts()) {
			var paidIn = paid.get(total.currency());
			result.put(total.currency(), new Balance(total, paidIn, total.minusFloorZero(paidIn)));
		}
		return result;
	}

	public PaymentStatus paymentStatus() {
		var all = balances().values();
		if (!all.isEmpty() && all.stream().allMatch(Balance::settled)) {
			return PaymentStatus.PAID;
		}
		return all.stream().anyMatch(b -> b.paid().isPositive()) ? PaymentStatus.PARTIAL : PaymentStatus.UNPAID;
	}

	/**
	 * Applies a signed ledger movement (+payment, -reversal, +/-adjustment) to the cached paid amount of ITS currency.
	 * The currency must be one of the reservation's; the result may not be negative. A new CASH payment above the
	 * remaining balance is refused by {@code PaymentServiceImpl} (D3); adjustments keep the arithmetic here and the due amount floors at zero.
	 */
	public void applyLedger(Money signed) {
		if (!totals.has(signed.currency())) {
			throw new DomainRuleViolation("currency_invalid", "This reservation has no " + signed.currency() + " balance");
		}
		var next = paid.get(signed.currency()).plus(signed);
		if (next.isNegative()) {
			throw new DomainRuleViolation("paid_negative", "Paid amount in " + signed.currency() + " cannot go below zero");
		}
		var rebuilt = CurrencyTotals.empty();
		for (var c : paid.currencies()) {
			if (c != signed.currency()) {
				rebuilt = rebuilt.plus(paid.get(c));
			}
		}
		this.paid = rebuilt.plus(next);
	}

	// ---- queries ---------------------------------------------------------------------------------------------

	/** Quantity this reservation holds per stock position (a product reserved in HTG and in USD on one reservation adds up). */
	public Map<ItemKey, Integer> heldQuantities() {
		var held = new TreeMap<ItemKey, Integer>();
		for (var l : lines) {
			held.merge(l.itemKey(), l.quantity(), Integer::sum);
		}
		return held;
	}

	private void require(boolean ok, String message) {
		if (!ok) {
			throw new DomainRuleViolation("invalid_status", message + " (current status: " + status + ")");
		}
	}

	private void move(ReservationStatus to, String code, String note, Instant now, Actor actor) {
		history.add(new StatusChange(status, to, code, note, now, actor));
		this.status = to;
	}

	/** Does this phone number identify the person who made the reservation? (see {@link Contact#phoneMatches}) */
	public boolean phoneMatches(String typed) {
		return contact.phoneMatches(typed);
	}

	public UUID id() { return id; }
	public String reference() { return reference; }
	public String locale() { return locale; }
	public Contact contact() { return contact; }
	public UUID customerId() { return customerId; }
	public List<ReservationLine> lines() { return lines; }
	public CurrencyTotals totals() { return totals; }
	public CurrencyTotals paid() { return paid; }
	public String pickupSnapshotJson() { return pickupSnapshotJson; }
	public Instant createdAt() { return createdAt; }
	public ReservationStatus status() { return status; }
	public Instant readyAt() { return readyAt; }
	public Instant expiresAt() { return expiresAt; }
	public List<StatusChange> history() { return List.copyOf(history); }
	public List<ReservationNote> notes() { return List.copyOf(notes); }
	/** Null for a pickup order. */
	public DeliveryDetails delivery() { return delivery; }
	/** How the customer chose to pay; null on orders placed before the choice was recorded. */
	public PaymentMethod paymentMethod() { return paymentMethod; }
	public Instant dispatchedAt() { return dispatchedAt; }
}
