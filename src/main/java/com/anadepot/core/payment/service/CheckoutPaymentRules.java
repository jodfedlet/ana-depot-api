package com.anadepot.core.payment.service;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.reservation.model.FulfillmentMethod;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.util.List;

/**
 * The one answer to "how can a customer pay right now": for a way of receiving the order and a currency, from the store's configuration and the provider's real availability.
 * Used both to offer methods and to refuse one that is not offered, so the two can never disagree.
 */
public interface CheckoutPaymentRules {

	boolean offered(PaymentMethod method, FulfillmentMethod fulfillment, SupportedCurrency currency);

	/** Online and mobile money first, cash last. */
	List<PaymentMethod> offered(FulfillmentMethod fulfillment, SupportedCurrency currency);
}
