package com.anadepot.core.reservation.service;

import com.anadepot.core.reservation.model.Contact;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.util.List;
import java.util.UUID;

/**
 * A guest (or signed-in) customer's reservation request. Prices are NOT supplied by the client: the server computes the
 * applied price from the catalog for the requested currency. The same product may appear once per currency.
 */
public record SubmitReservationCommand(List<Line> lines, Contact contact, String locale, String pickupSnapshotJson,
		Actor actor, String idempotencyKey, String termsVersion, com.anadepot.core.payment.model.PaymentMethod paymentMethod, boolean termsAcknowledged, Delivery delivery) {

	/** Home delivery: the address and the fee the customer was SHOWN. The fee charged is computed by the server; a different one refuses the order so nobody pays a price they did not see. */
	public record Delivery(com.anadepot.core.delivery.model.DeliveryAddress address, java.math.BigDecimal expectedFee) {
	}

	/** A pickup order. */
	public SubmitReservationCommand(List<Line> lines, Contact contact, String locale, String pickupSnapshotJson, Actor actor, String idempotencyKey, String termsVersion,
			com.anadepot.core.payment.model.PaymentMethod paymentMethod, boolean termsAcknowledged) {
		this(lines, contact, locale, pickupSnapshotJson, actor, idempotencyKey, termsVersion, paymentMethod, termsAcknowledged, null);
	}

	/** Callers that never deal with terms (tests, internal use): the acceptance time is recorded, as before the terms became optional. */
	public SubmitReservationCommand(List<Line> lines, Contact contact, String locale, String pickupSnapshotJson, Actor actor, String idempotencyKey, String termsVersion,
			com.anadepot.core.payment.model.PaymentMethod paymentMethod) {
		this(lines, contact, locale, pickupSnapshotJson, actor, idempotencyKey, termsVersion, paymentMethod, true);
	}

	/** Without a payment method (reservation only / pay later): the behaviour every caller had before MonCash and NatCash existed. */
	public SubmitReservationCommand(List<Line> lines, Contact contact, String locale, String pickupSnapshotJson, Actor actor, String idempotencyKey, String termsVersion) {
		this(lines, contact, locale, pickupSnapshotJson, actor, idempotencyKey, termsVersion, null);
	}

	/** Without a terms version (tests, internal callers): the acceptance time is still recorded, the version stays null. */
	public SubmitReservationCommand(List<Line> lines, Contact contact, String locale, String pickupSnapshotJson, Actor actor, String idempotencyKey) {
		this(lines, contact, locale, pickupSnapshotJson, actor, idempotencyKey, null);
	}

	/** The version of the terms the customer accepted, as configured by the business ({@code ana.legal.terms-version}); null when none is configured. */
	public SubmitReservationCommand withTermsVersion(String version) {
		return new SubmitReservationCommand(lines, contact, locale, pickupSnapshotJson, actor, idempotencyKey, version, paymentMethod, termsAcknowledged, delivery);
	}

	/** The customer chose to pay with MonCash or NatCash (must be a method the store offers right now); null = reservation only. */
	public SubmitReservationCommand withPaymentMethod(com.anadepot.core.payment.model.PaymentMethod method) {
		return new SubmitReservationCommand(lines, contact, locale, pickupSnapshotJson, actor, idempotencyKey, termsVersion, method, termsAcknowledged, delivery);
	}

	public SubmitReservationCommand withDelivery(Delivery next) {
		return new SubmitReservationCommand(lines, contact, locale, pickupSnapshotJson, actor, idempotencyKey, termsVersion, paymentMethod, termsAcknowledged, next);
	}

	/**
	 * Whether the customer accepted terms with this order. When the store has published no terms nothing is accepted and no acceptance time is recorded; when terms are published
	 * the REST layer refuses an order that did not accept them, so a command with {@code false} only exists for stores without terms.
	 */
	public SubmitReservationCommand withTermsAcknowledged(boolean acknowledged) {
		return new SubmitReservationCommand(lines, contact, locale, pickupSnapshotJson, actor, idempotencyKey, termsVersion, paymentMethod, acknowledged, delivery);
	}

	public record Line(UUID productId, UUID variantId, int quantity, SupportedCurrency currency) {
	}
}
