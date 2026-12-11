package com.anadepot.core.payment.service;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.shared.Actor;
import java.util.UUID;

/** What a change of payment method does to MonCash / NatCash instructions. Both run inside the caller's transaction, under the order's lock. */
public interface ManualInstructions {

	/** Refuses ({@code payment_in_progress}) while a receipt is waiting for the store or was confirmed. */
	void requireReplaceable(UUID reservationId);

	/** Closes instructions nobody claimed and issues new ones when {@code next} is MonCash or NatCash. */
	void replace(Reservation reservation, PaymentMethod next, Actor actor);
}
