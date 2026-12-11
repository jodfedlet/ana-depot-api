package com.anadepot.core.reservation.service;

import com.anadepot.core.delivery.model.DeliveryAddress;
import com.anadepot.core.delivery.model.DeliveryQuote;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.reservation.model.QuotedLine;
import com.anadepot.core.shared.money.Money;
import java.util.List;

/**
 * What an order WOULD cost, computed exactly as placing it would: catalog prices, the delivery fee of the address and the payment methods offered. It holds no stock and stores nothing;
 * placing the order prices everything again.
 */
public interface CheckoutQuoteService {

	/**
	 * {@code destination} null = pickup. {@code delivery} is null for a pickup quote. {@code total} is null when delivery was asked for and is not available there, so no screen can show a
	 * total that cannot be ordered. {@code paymentMethods} are those of the quoted way of receiving the order (empty when it is not available).
	 */
	record Quote(List<QuotedLine> lines, Money subtotal, DeliveryQuote delivery, Money total, List<PaymentMethod> paymentMethods) {
	}

	Quote quote(List<SubmitReservationCommand.Line> lines, DeliveryAddress destination);
}
