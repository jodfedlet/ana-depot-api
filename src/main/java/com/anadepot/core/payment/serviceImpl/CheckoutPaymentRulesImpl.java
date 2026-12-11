package com.anadepot.core.payment.serviceImpl;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.service.CheckoutGateway;
import com.anadepot.core.payment.service.CheckoutPaymentRules;
import com.anadepot.core.payment.service.PaymentMethodSettingsService;
import com.anadepot.core.reservation.model.FulfillmentMethod;
import com.anadepot.core.settings.service.CheckoutSettingsService;
import com.anadepot.core.shared.money.SupportedCurrency;
import java.util.List;
import java.util.stream.Stream;

public class CheckoutPaymentRulesImpl implements CheckoutPaymentRules {

	private final CheckoutSettingsService settings;
	private final PaymentMethodSettingsService manualMethods;
	private final CheckoutGateway gateway;

	public CheckoutPaymentRulesImpl(CheckoutSettingsService settings, PaymentMethodSettingsService manualMethods, CheckoutGateway gateway) {
		this.settings = settings;
		this.manualMethods = manualMethods;
		this.gateway = gateway;
	}

	@Override
	public boolean offered(PaymentMethod method, FulfillmentMethod fulfillment, SupportedCurrency currency) {
		return switch (method) {
			case CASH_AT_PICKUP -> fulfillment == FulfillmentMethod.PICKUP && settings.get().cashAtPickup();
			case CASH_ON_DELIVERY -> fulfillment == FulfillmentMethod.DELIVERY && settings.get().cashOnDelivery();
			case STRIPE_CHECKOUT -> settings.get().cardPayments() && gateway.enabled() && gateway.availability() == CheckoutGateway.Availability.AVAILABLE && gateway.eligibleCurrencies().contains(currency);
			case MONCASH, NATCASH -> manualMethods.availableMethods().contains(method);
		};
	}

	@Override
	public List<PaymentMethod> offered(FulfillmentMethod fulfillment, SupportedCurrency currency) {
		return Stream.of(PaymentMethod.STRIPE_CHECKOUT, PaymentMethod.MONCASH, PaymentMethod.NATCASH, PaymentMethod.CASH_ON_DELIVERY, PaymentMethod.CASH_AT_PICKUP)
				.filter(m -> offered(m, fulfillment, currency)).toList();
	}
}
