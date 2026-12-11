package com.anadepot.core.reservation.service;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.shared.Actor;

/**
 * What the reservation use cases tell the payment side, inside THEIR transaction: a reservation was submitted (optionally with MonCash / NatCash chosen) and a reservation ended.
 * Keeps {@code core.reservation} free of payment rules while payments and team alerts commit or roll back with the reservation.
 */
public interface ReservationPaymentHook {

	/**
	 * Refuses (before any stock is held) a payment method that is not available right now for this way of receiving the order, and returns the method to record on the order.
	 * {@code requested} null means "pay at the store when collecting" for a pickup order; a delivery order must name its method.
	 */
	PaymentMethod resolveChoice(PaymentMethod requested, com.anadepot.core.reservation.model.FulfillmentMethod fulfillment, com.anadepot.core.shared.money.SupportedCurrency currency);

	/** Issues the payment instructions when MonCash or NatCash was chosen and alerts the team (new reservation, payment required). */
	void onSubmitted(Reservation reservation, PaymentMethod method, Actor actor);

	/** The reservation was rejected, cancelled or expired: closes a payment nobody claimed, flags one that needs staff, alerts the team of a customer cancellation. */
	void onClosed(Reservation reservation, Actor actor);
}
