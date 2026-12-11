package com.anadepot.core.payment.service;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.shared.Actor;

/** The customer's choice of another way to pay an order that is open and not paid, e.g. after an online payment failed. The order itself, its stock and its total do not change. */
public interface PaymentChoiceService {

	/** Ownership is proven like for a payment (the owner's account, or reference and phone). Choosing the current method again changes nothing. */
	Reservation choose(ReservationAccess access, PaymentMethod method, Actor actor);
}
