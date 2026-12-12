package com.anadepot.core.reservation.serviceImpl;

import com.anadepot.core.catalog.service.CatalogService;
import com.anadepot.core.customer.model.Customer;
import com.anadepot.core.customer.repository.CustomerRepository;
import com.anadepot.core.delivery.model.DeliveryQuote;
import com.anadepot.core.delivery.service.DeliveryService;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.reservation.model.DeliveryDetails;
import com.anadepot.core.reservation.model.FulfillmentMethod;
import com.anadepot.core.shared.money.CurrencyTotals;
import com.anadepot.core.inventory.model.InventoryItem;
import com.anadepot.core.inventory.model.MovementType;
import com.anadepot.core.inventory.model.StockMovement;
import com.anadepot.core.inventory.model.StockReason;
import com.anadepot.core.inventory.repository.InventoryRepository;
import com.anadepot.core.reservation.model.ItemKey;
import com.anadepot.core.reservation.model.RejectReason;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.reservation.model.ReservationLine;
import com.anadepot.core.reservation.model.ReservationStatus;
import com.anadepot.core.reservation.service.HoldPolicy;
import com.anadepot.core.reservation.repository.PickupSnapshotProvider;
import com.anadepot.core.reservation.repository.ReservationRepository;
import com.anadepot.core.reservation.service.ReservationService;
import com.anadepot.core.reservation.service.SubmitReservationCommand;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.ActorKind;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.DomainEvent;
import com.anadepot.core.notification.model.NotificationRequest;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.notification.service.NotificationRecorder;
import com.anadepot.core.shared.DomainEventRecorder;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.Fingerprint;
import com.anadepot.core.shared.IdempotencyService;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.core.shared.OperationMetrics;
import com.anadepot.core.shared.TransactionBoundary;
import com.anadepot.core.reservation.service.ReservationLimits;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Concurrency strategy (see docs/adr/0009): stock rows are locked with {@code SELECT ... FOR UPDATE} in a stable
 * order (ItemKey order) inside the use-case transaction, so two customers can never both take the last unit and two
 * transactions can never deadlock on the same set of rows. The reservation row is locked for every transition and
 * payment. Optimistic {@code version} columns and database constraints are a second line of defence.
 */
public class ReservationServiceImpl implements ReservationService {

	private static final String REF_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // no 0/O/1/I

	private final ReservationRepository reservations;
	private final InventoryRepository inventory;
	private final CatalogService catalog;
	private final CustomerRepository customers;
	private final AuditRecorder audit;
	private final DomainEventRecorder events;
	private final OperationMetrics metrics;
	private final NotificationRecorder notifications;
	private final IdempotencyService idempotency;
	private final TransactionBoundary tx;
	private final Clock clock;
	private final PickupSnapshotProvider pickup;
	private final HoldPolicy holdPolicy;
	private final ReservationLimits limits;
	private final com.anadepot.core.reservation.service.ReservationPaymentHook paymentHook;
	private final DeliveryService deliveries;
	private final SecureRandom random = new SecureRandom();

	public ReservationServiceImpl(ReservationRepository reservations, InventoryRepository inventory, CatalogService catalog,
			CustomerRepository customers, AuditRecorder audit, DomainEventRecorder events, OperationMetrics metrics,
			IdempotencyService idempotency, TransactionBoundary tx, Clock clock, PickupSnapshotProvider pickup, NotificationRecorder notifications, HoldPolicy holdPolicy,
			ReservationLimits limits, com.anadepot.core.reservation.service.ReservationPaymentHook paymentHook, DeliveryService deliveries) {
		this.deliveries = deliveries;
		this.paymentHook = paymentHook;
		this.limits = limits;
		this.holdPolicy = holdPolicy;
		this.pickup = pickup;
		this.notifications = notifications;
		this.reservations = reservations;
		this.inventory = inventory;
		this.catalog = catalog;
		this.customers = customers;
		this.audit = audit;
		this.events = events;
		this.metrics = metrics;
		this.idempotency = idempotency;
		this.tx = tx;
		this.clock = clock;
	}

	// ---- submit ---------------------------------------------------------------------------------------------

	@Override
	public Reservation submit(SubmitReservationCommand cmd) {
		if (cmd.lines() == null || cmd.lines().isEmpty()) {
			throw new DomainRuleViolation("cart_empty", "A reservation needs at least one line");
		}
		var fulfillment = cmd.delivery() == null ? FulfillmentMethod.PICKUP : FulfillmentMethod.DELIVERY;
		var fingerprint = fingerprintOf(cmd);
		return idempotency.run(cmd.idempotencyKey(), scope(cmd.actor()), "reservation.submit", fingerprint, () -> {
			// before anything is held: an unavailable method is refused on its own, whatever the frontend showed. Only for a NEW order: repeating a request that already
			// placed one returns that order, even if the method has been switched off since
			var method = paymentHook.resolveChoice(cmd.paymentMethod(), fulfillment, cmd.lines().getFirst().currency());
			return tx.inTransaction(() -> doSubmit(cmd, method).id());
		}, this::get);
	}

	/** The same inputs as before delivery existed give the same fingerprint; a delivery adds its address and the fee shown. */
	private static String fingerprintOf(SubmitReservationCommand cmd) {
		var parts = new ArrayList<Object>(java.util.List.of(cmd.lines(), cmd.contact(), cmd.locale()));
		if (cmd.paymentMethod() != null) {
			parts.add(cmd.paymentMethod());
		}
		if (cmd.delivery() != null) {
			parts.add(cmd.delivery().address().fingerprint() + "|" + cmd.delivery().expectedFee());   // field by field: the record's toString is redacted
		}
		return Fingerprint.of(parts.toArray());
	}

	private Reservation doSubmit(SubmitReservationCommand cmd, PaymentMethod method) {
		var now = clock.instant();
		enforceCurrencyAndCaps(cmd);
		// Pickup must be available; the CURRENT settings are frozen on the reservation. A caller-supplied snapshot (tests only) wins.
		var pickupSnapshot = cmd.delivery() != null ? null : cmd.pickupSnapshotJson() != null ? cmd.pickupSnapshotJson() : pickup.currentSnapshotJson();
		var lines = new ArrayList<ReservationLine>();
		var seen = new HashSet<String>();
		var needed = new TreeMap<ItemKey, Integer>();
		for (var req : cmd.lines()) {
			if (!seen.add(req.productId() + "|" + req.variantId())) {
				throw new DomainRuleViolation("duplicate_line", "Send one line per product and variant");
			}
			var product = catalog.getProduct(req.productId());
			var applied = product.quote(req.variantId(), req.currency(), req.quantity());
			var line = new ReservationLine(UUID.randomUUID(), product.id(), req.variantId(), product.name().in(cmd.locale()), product.sku(),
					catalog.describeVariant(product, req.variantId(), cmd.locale()), product.unit(), req.quantity(), applied.unitPrice(),
					applied.kind(), applied.tierMinQuantity(), applied.lineTotal(req.quantity()));
			lines.add(line);
			// The same stock position is shared by every currency: quantities of one product add up.
			needed.merge(line.itemKey(), line.quantity(), Integer::sum);
		}
		var delivery = cmd.delivery() == null ? null : promisedDelivery(cmd.delivery(), CurrencyTotals.sum(lines.stream().map(ReservationLine::lineTotal).toList()));
		for (var entry : needed.entrySet()) { // ItemKey order = lock order
			var item = lockItem(entry.getKey());
			inventory.save(item.reserve(entry.getValue()));
		}
		var contact = cmd.contact();
		var customer = customerOf(cmd.actor(), contact, now);
		var submitted = Reservation.submit(UUID.randomUUID(), newReference(), cmd.locale(), contact, customer.id(), lines, pickupSnapshot, now, delivery, method);
		if (cmd.termsAcknowledged()) {
			submitted.acknowledgeTerms(cmd.termsVersion(), now);   // the terms were accepted by submitting (the REST layer refuses a request without acknowledgement when terms are published)
		}
		var reservation = reservations.save(submitted);
		var submitter = cmd.actor() == null ? Actor.guest() : cmd.actor();
		record(reservation, "reservation.submitted", "RESERVATION_SUBMITTED", submitter, null, null);
		paymentHook.onSubmitted(reservation, method, submitter);   // MonCash / NatCash instructions (when chosen) and the team's alerts, in this same transaction
		return reservation;
	}

	/**
	 * A signed-in customer uses their own registered record. A guest always gets a new unverified guest record: the same phone
	 * number is not proof that this is the same person, so it never attaches the reservation to an existing customer.
	 */
	private Customer customerOf(Actor actor, com.anadepot.core.reservation.model.Contact contact, Instant now) {
		var phone = Customer.normalizePhone(contact.phone());
		if (actor != null && actor.kind() == ActorKind.CUSTOMER && actor.userId() != null) {
			return customers.findByAuthUserId(actor.userId())
					.orElseGet(() -> customers.save(new Customer(UUID.randomUUID(), contact.firstName(), contact.lastName(), contact.dialCode(), phone, contact.email(), actor.userId(), now)));
		}
		return customers.save(new Customer(UUID.randomUUID(), contact.firstName(), contact.lastName(), contact.dialCode(), phone, contact.email(), null, now));
	}

	/**
	 * One currency per reservation, and the abuse caps of SEC-001 ({@link ReservationLimits}): units per order for everyone; for the submitter (a guest's phone, or a signed-in
	 * account) the number of orders waiting for review and the units of each product held by those orders, this one included. The submitter's advisory lock is taken BEFORE
	 * anything is counted and is held until the transaction ends, so concurrent submits of one submitter are serialised and cannot pass a cap together.
	 */
	private void enforceCurrencyAndCaps(SubmitReservationCommand cmd) {
		var currencies = new HashSet<SupportedCurrency>();
		var perItem = new TreeMap<ItemKey, Integer>();
		int units = 0;
		for (var line : cmd.lines()) {
			if (line.quantity() < 1) {
				throw new DomainRuleViolation("quantity_invalid", "Quantity must be at least 1");
			}
			currencies.add(line.currency());
			perItem.merge(new ItemKey(line.productId(), line.variantId()), line.quantity(), Math::addExact);
			units = Math.addExact(units, line.quantity());
		}
		if (currencies.size() != 1) {
			throw new DomainRuleViolation("mixed_currency", "A reservation uses exactly one currency. Choose HTG or USD.");
		}
		if (units > limits.maxUnitsPerOrder()) {
			throw new DomainRuleViolation("order_quantity_limit", "One order is limited to " + limits.maxUnitsPerOrder() + " units in total. Contact the store for a larger order.");
		}
		if (guest(cmd.actor())) {
			for (var quantity : perItem.values()) {
				if (quantity > limits.guestMaxUnitsPerItem()) {
					throw guestQuantityLimit();
				}
			}
			var contact = cmd.contact();
			var phone = Customer.normalizePhone(contact.phone());
			reservations.lockGuestPhone(contact.dialCode() + ":" + phone);
			if (reservations.countPendingGuestReservations(contact.dialCode(), phone) >= limits.guestMaxPending()) {
				throw new DomainRuleViolation("guest_pending_limit", "This phone number already has the maximum number of reservations waiting for the store.");
			}
			if (exceedsHeld(perItem, reservations.pendingGuestUnits(contact.dialCode(), phone), limits.guestMaxUnitsPerItem())) {
				throw guestQuantityLimit();
			}
			return;
		}
		var account = cmd.actor().userId();
		for (var quantity : perItem.values()) {
			if (quantity > limits.customerMaxUnitsPerItem()) {
				throw customerQuantityLimit();
			}
		}
		reservations.lockAccountOrders(account);
		if (reservations.countPendingAccountReservations(account) >= limits.customerMaxPending()) {
			throw new DomainRuleViolation("customer_pending_limit", "Your account already has the maximum number of orders waiting for the store. Wait until the store reviews them.");
		}
		if (exceedsHeld(perItem, reservations.pendingAccountUnits(account), limits.customerMaxUnitsPerItem())) {
			throw customerQuantityLimit();
		}
	}

	/** Would this order take the submitter's units of any one product (orders waiting for review plus this one) above {@code max}? */
	private static boolean exceedsHeld(java.util.Map<ItemKey, Integer> requested, java.util.Map<ItemKey, Integer> alreadyPending, int max) {
		for (var entry : requested.entrySet()) {
			if ((long) alreadyPending.getOrDefault(entry.getKey(), 0) + entry.getValue() > max) {
				return true;
			}
		}
		return false;
	}

	private DomainRuleViolation guestQuantityLimit() {
		return new DomainRuleViolation("guest_quantity_limit", "A guest reservation is limited to " + limits.guestMaxUnitsPerItem() + " units of each product. Sign in for a larger quantity.");
	}

	private DomainRuleViolation customerQuantityLimit() {
		return new DomainRuleViolation("customer_quantity_limit", "Orders waiting for the store may hold at most " + limits.customerMaxUnitsPerItem()
				+ " units of each product. Contact the store for a larger quantity.");
	}

	private static boolean guest(Actor actor) {
		return actor == null || actor.kind() != ActorKind.CUSTOMER || actor.userId() == null;
	}

	/** The delivery this order gets, priced HERE from the store's zones; the client's figure is only compared with it. */
	private DeliveryDetails promisedDelivery(SubmitReservationCommand.Delivery requested, CurrencyTotals items) {
		var address = requested.address().requireComplete();
		var subtotal = items.amounts().iterator().next();   // one currency per order, checked above
		DeliveryQuote quote = deliveries.quote(address, subtotal);
		switch (quote.status()) {
			case DISABLED -> throw new DomainRuleViolation("delivery_unavailable", "Home delivery is not available right now");
			case OUTSIDE_AREA -> throw new DomainRuleViolation("delivery_outside_area", "The store does not deliver to this address");
			case ZONE_PAUSED -> throw new DomainRuleViolation("delivery_zone_paused", "Delivery to this area is paused");
			case CURRENCY_NOT_SERVED -> throw new DomainRuleViolation("delivery_currency_unavailable", "Delivery to this area is not priced in " + subtotal.currency());
			case BELOW_MINIMUM -> throw new DomainRuleViolation("delivery_minimum_not_reached", "Delivery to this area starts at " + quote.rate().minimumOrder());
			case AVAILABLE -> {
			}
		}
		var fee = quote.rate().fee();
		if (requested.expectedFee() == null || requested.expectedFee().compareTo(fee.amount()) != 0) {
			throw new DomainRuleViolation("delivery_fee_changed", "The delivery fee for this address is " + fee);
		}
		var zone = quote.zone();
		return new DeliveryDetails(zone.id(), zone.name(), fee, address, zone.minDays(), zone.maxDays());
	}

	// ---- transitions ----------------------------------------------------------------------------------------

	@Override
	public Reservation accept(UUID id, Actor actor, String key) {
		return transition(id, actor, key, "accept", "", r -> r.accept(actor, clock.instant()), "reservation.confirmed", "RESERVATION_ACCEPTED", null);
	}

	@Override
	public Reservation reject(UUID id, Actor actor, RejectReason reason, String note, String key) {
		return transition(id, actor, key, "reject", reason + "|" + note, r -> r.reject(actor, clock.instant(), reason, note), "reservation.rejected", "RESERVATION_REJECTED", reason == null ? null : reason.name());
	}

	@Override
	public Reservation startPreparing(UUID id, Actor actor, String key) {
		return transition(id, actor, key, "preparing", "", r -> r.startPreparing(actor, clock.instant()), "reservation.preparing", "RESERVATION_PREPARING", null);
	}

	@Override
	public Reservation markReady(UUID id, Actor actor, Instant expiresAt, String key) {
		return transition(id, actor, key, "ready", String.valueOf(expiresAt), r -> {
			var now = clock.instant();
			// D6: the pickup deadline is fixed now and never moves with later settings changes. An order already paid in full has none: the store does not release goods the customer bought.
			var deadline = expiresAt != null ? expiresAt : r.paymentStatus() == com.anadepot.core.reservation.model.PaymentStatus.PAID ? null : now.plus(holdPolicy.holdPeriod());
			r.markReady(actor, now, deadline);
		}, "reservation.ready_for_pickup", "RESERVATION_READY", null);
	}

	@Override
	public Reservation collect(UUID id, Actor actor, String key) {
		return transition(id, actor, key, "collect", "", r -> r.collect(actor, clock.instant()), "reservation.collected", "RESERVATION_COLLECTED", null);
	}

	@Override
	public Reservation dispatch(UUID id, Actor actor, String key) {
		return transition(id, actor, key, "dispatch", "", r -> r.dispatch(actor, clock.instant()), "reservation.out_for_delivery", "ORDER_OUT_FOR_DELIVERY", null);
	}

	@Override
	public Reservation deliveryFailed(UUID id, Actor actor, String reason, String key) {
		return transition(id, actor, key, "delivery-failed", reason, r -> r.deliveryFailed(actor, clock.instant(), reason), "reservation.delivery_failed", "ORDER_DELIVERY_FAILED", reason);
	}

	@Override
	public Reservation cancel(UUID id, Actor actor, String reason, String key) {
		return transition(id, actor, key, "cancel", reason, r -> r.cancel(actor, clock.instant(), reason), "reservation.cancelled", "RESERVATION_CANCELLED", reason);
	}

	@Override
	public Reservation expire(UUID id, Actor actor, String key) {
		return transition(id, actor, key, "expire", "", r -> r.expire(actor, clock.instant()), "reservation.expired", "RESERVATION_EXPIRED", null);
	}

	@Override
	public Reservation cancelByCustomer(String reference, String phone, Actor actor, String reason) {
		var found = lookup(reference, phone).orElseThrow(() -> NotFoundException.withCode("reservation_not_found", "No reservation matches this reference and phone number."));
		if (found.status() == ReservationStatus.CANCELLED) {
			return found;   // a retry after success: nothing changes
		}
		var cancelActor = actor == null ? Actor.guest() : actor;
		return tx.inTransaction(() -> {
			var reservation = reservations.findByIdForUpdate(found.id()).orElseThrow(() -> new NotFoundException("Reservation", found.id()));
			if (reservation.status() == ReservationStatus.CANCELLED) {
				return reservation;
			}
			var before = reservation.status();
			reservation.cancelByCustomer(cancelActor, clock.instant(), reason);
			applyStockEffects(reservation, before);
			reservations.save(reservation);
			paymentHook.onClosed(reservation, cancelActor);
			// the audit trail never holds the customer's own words: only that a reason was given and how long it was
			record(reservation, "reservation.cancelled_by_customer", "RESERVATION_CANCELLED_BY_CUSTOMER", cancelActor, before, "customer reason (" + reason.strip().length() + " characters)");
			return reservation;
		});
	}

	@Override
	public int expireOverdue() {
		int expired = 0;
		var now = clock.instant();
		for (var id : reservations.findPendingPastReview(now.minus(limits.pendingReviewTtl()), 100)) {
			expired += expireQuietly(id);
		}
		for (var id : reservations.findReadyPastDeadline(now, 100)) {
			expired += expireQuietly(id);
		}
		return expired;
	}

	/** One expiry. A reservation that already moved on is skipped, so a second pass and a concurrent pass are safe. */
	private int expireQuietly(UUID id) {
		try {
			expire(id, Actor.system(), null);
			return 1;
		} catch (DomainRuleViolation e) {   // NotFoundException is one too
			return 0;
		}
	}

	@Override
	public int remindExpiring() {
		var now = clock.instant();
		int queued = 0;
		for (var id : reservations.findReadyNeedingReminder(now, now.plus(holdPolicy.reminderLead()), 100)) {
			queued += tx.inTransaction(() -> {
				var r = reservations.findByIdForUpdate(id).orElse(null);
				if (r == null || r.status() != ReservationStatus.READY_FOR_PICKUP || r.expiresAt() == null) {
					return 0;
				}
				// the unique dedupe key (type + reservation) makes a second pass, or a second instance, a no-op
				notifications.record(NotificationRequest.reservation(NotificationType.RESERVATION_EXPIRING, r.id(), r.locale(), r.contact().email()));
				return 1;
			});
		}
		return queued;
	}

	@Override
	public Reservation get(UUID id) {
		return reservations.findById(id).orElseThrow(() -> new NotFoundException("Reservation", id));
	}

	@Override
	public Optional<Reservation> lookup(String reference, String phone) {
		if (reference == null || phone == null) {
			return Optional.empty();
		}
		var normalized = reference.strip().toUpperCase(java.util.Locale.ROOT).replaceAll("\\s+", "");
		return reservations.findByReference(normalized).filter(r -> r.phoneMatches(phone));
	}

	private Reservation transition(UUID id, Actor actor, String key, String op, String params, Consumer<Reservation> action,
			String eventType, String auditAction, String reason) {
		var fingerprint = Fingerprint.of(id, op, params);
		return idempotency.run(key, scope(actor), "reservation." + op, fingerprint, () -> tx.inTransaction(() -> {
			var reservation = reservations.findByIdForUpdate(id).orElseThrow(() -> new NotFoundException("Reservation", id));
			var before = reservation.status();
			action.accept(reservation);
			applyStockEffects(reservation, before);
			reservations.save(reservation);
			if (before.isOpen() && !reservation.status().isOpen() && reservation.status() != ReservationStatus.COLLECTED) {
				paymentHook.onClosed(reservation, actor);   // rejected / cancelled / expired: a payment nobody claimed is closed, one with a receipt is flagged for staff
			}
			record(reservation, eventType, auditAction, actor, before, reason);
			return reservation.id();
		}), this::get);
	}

	/** Leaving an open status without collecting releases the held stock; collecting hands the goods over. */
	private void applyStockEffects(Reservation reservation, ReservationStatus before) {
		var after = reservation.status();
		boolean release = before.isOpen() && (after == ReservationStatus.REJECTED || after == ReservationStatus.CANCELLED || after == ReservationStatus.EXPIRED);
		boolean handOver = before == ReservationStatus.READY_FOR_PICKUP && after == ReservationStatus.COLLECTED;
		if (!release && !handOver) {
			return;
		}
		for (var entry : reservation.heldQuantities().entrySet()) { // stable lock order
			var item = lockItem(entry.getKey());
			if (release) {
				inventory.save(item.release(entry.getValue()));
			} else {
				var next = item.handOver(entry.getValue());
				inventory.save(next);
				if (item.tracked()) {
					inventory.saveMovement(new StockMovement(UUID.randomUUID(), item.id(), MovementType.SALE, next.onHand() - item.onHand(), next.onHand(),
							StockReason.SALE, reservation.id(), reservation.reference(), clock.instant(), null));
				}
			}
		}
	}

	private InventoryItem lockItem(ItemKey key) {
		return inventory.findForUpdate(key.productId(), key.variantId())
				.orElseThrow(() -> new DomainRuleViolation("inventory_not_configured", "No stock position exists for product " + key.productId()));
	}

	/** The customer message of a reservation event; null for events customers are not mailed about (internal notes). */
	private static NotificationType notificationOf(String eventType) {
		return switch (eventType) {
			case "reservation.submitted" -> NotificationType.RESERVATION_SUBMITTED;
			case "reservation.confirmed" -> NotificationType.RESERVATION_CONFIRMED;
			case "reservation.rejected" -> NotificationType.RESERVATION_REJECTED;
			case "reservation.preparing" -> NotificationType.RESERVATION_PREPARING;
			case "reservation.ready_for_pickup" -> NotificationType.RESERVATION_READY_FOR_PICKUP;
			case "reservation.collected" -> NotificationType.RESERVATION_COLLECTED;
			case "reservation.cancelled" -> NotificationType.RESERVATION_CANCELLED;
			case "reservation.expired" -> NotificationType.RESERVATION_EXPIRED;
			case "reservation.cancelled_by_customer" -> NotificationType.RESERVATION_CANCELLED_BY_CUSTOMER;
			case "reservation.out_for_delivery" -> NotificationType.RESERVATION_OUT_FOR_DELIVERY;
			case "reservation.delivery_failed" -> NotificationType.RESERVATION_DELIVERY_FAILED;
			default -> null;
		};
	}

	private void record(Reservation r, String eventType, String auditAction, Actor actor, ReservationStatus before, String reason) {
		Map<String, Object> payload = new LinkedHashMap<>();
		payload.put("reference", r.reference());
		payload.put("status", r.status().name());
		payload.put("locale", r.locale());
		var totals = new LinkedHashMap<String, Object>();
		r.totals().amounts().forEach(m -> totals.put(m.currency().name(), m.amount().toPlainString()));
		payload.put("totals", totals); // no personal data in events: consumers load the reservation by id
		events.record(new DomainEvent(eventType, "reservation", r.id(), r.history().size(), payload));
		// The customer message is recorded in THIS transaction (it commits or rolls back with the operation) and is sent later by the dispatcher, never here.
		// a packed delivery order is not "ready for pickup": its customer is told when it leaves
		var notification = r.fulfillmentMethod() == FulfillmentMethod.DELIVERY && eventType.equals("reservation.ready_for_pickup") ? null : notificationOf(eventType);
		if (notification != null) {
			var request = NotificationRequest.reservation(notification, r.id(), r.locale(), r.contact().email());
			if (notification == NotificationType.RESERVATION_OUT_FOR_DELIVERY || notification == NotificationType.RESERVATION_DELIVERY_FAILED) {   // each dispatch and each failed attempt is announced (the history position keeps repeats distinct, a retried request never duplicates)
				request = new NotificationRequest(request.type(), request.reservationId(), null, null, request.locale(), request.recipientEmail(), request.dedupeKey() + ":" + r.history().size(), null);
			}
			notifications.record(request);
		}
		Map<String, Object> previous = before == null ? Map.of() : Map.of("status", before.name());
		audit.record(AuditEvent.of(auditAction, "reservation", r.id(), actor, previous, Map.of("status", r.status().name(), "reference", r.reference()), reason));
		metrics.count("reservation." + r.status().name().toLowerCase());
	}

	private String newReference() {
		for (int attempt = 0; attempt < 20; attempt++) {
			var sb = new StringBuilder("ANA-");
			for (int i = 0; i < 10; i++) {
				sb.append(REF_ALPHABET.charAt(random.nextInt(REF_ALPHABET.length())));
			}
			if (!reservations.referenceExists(sb.toString())) {
				return sb.toString();
			}
		}
		throw new IllegalStateException("Could not generate a unique reservation reference");
	}

	static String scope(Actor actor) {
		if (actor == null || actor.kind() == ActorKind.CUSTOMER && actor.userId() == null) {
			return "anonymous";
		}
		return actor.kind().name().toLowerCase() + ":" + (actor.userId() == null ? "system" : actor.userId());
	}
}
