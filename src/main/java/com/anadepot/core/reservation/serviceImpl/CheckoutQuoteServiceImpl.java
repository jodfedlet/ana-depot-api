package com.anadepot.core.reservation.serviceImpl;

import com.anadepot.core.catalog.service.CatalogService;
import com.anadepot.core.delivery.model.DeliveryAddress;
import com.anadepot.core.delivery.model.DeliveryQuote;
import com.anadepot.core.delivery.service.DeliveryService;
import com.anadepot.core.payment.service.CheckoutPaymentRules;
import com.anadepot.core.reservation.model.FulfillmentMethod;
import com.anadepot.core.reservation.model.QuotedLine;
import com.anadepot.core.reservation.service.CheckoutQuoteService;
import com.anadepot.core.reservation.service.SubmitReservationCommand;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.TransactionBoundary;
import com.anadepot.core.shared.money.Money;
import java.util.ArrayList;
import java.util.List;

public class CheckoutQuoteServiceImpl implements CheckoutQuoteService {

	private final CatalogService catalog;
	private final DeliveryService deliveries;
	private final CheckoutPaymentRules payments;
	private final TransactionBoundary tx;

	public CheckoutQuoteServiceImpl(CatalogService catalog, DeliveryService deliveries, CheckoutPaymentRules payments, TransactionBoundary tx) {
		this.catalog = catalog;
		this.deliveries = deliveries;
		this.payments = payments;
		this.tx = tx;
	}

	@Override
	public Quote quote(List<SubmitReservationCommand.Line> requested, DeliveryAddress destination) {
		if (requested == null || requested.isEmpty()) {
			throw new DomainRuleViolation("cart_empty", "A quote needs at least one line");
		}
		var currency = requested.getFirst().currency();
		if (requested.stream().anyMatch(l -> l.currency() != currency)) {
			throw new DomainRuleViolation("mixed_currency", "An order uses exactly one currency. Choose HTG or USD.");
		}
		List<QuotedLine> lines = tx.inTransaction(() -> {
			var priced = new ArrayList<QuotedLine>();
			for (var l : requested) {
				var applied = catalog.getProduct(l.productId()).quote(l.variantId(), currency, l.quantity());
				priced.add(new QuotedLine(l.productId(), l.variantId(), l.quantity(), applied.unitPrice(), applied.kind(), applied.lineTotal(l.quantity())));
			}
			return priced;
		});
		var subtotal = lines.stream().map(QuotedLine::lineTotal).reduce(Money.zero(currency), Money::plus);
		if (destination == null) {
			return new Quote(lines, subtotal, null, subtotal, payments.offered(FulfillmentMethod.PICKUP, currency));
		}
		DeliveryQuote delivery = deliveries.quote(destination, subtotal);
		if (!delivery.available()) {
			return new Quote(lines, subtotal, delivery, null, List.of());
		}
		return new Quote(lines, subtotal, delivery, subtotal.plus(delivery.rate().fee()), payments.offered(FulfillmentMethod.DELIVERY, currency));
	}
}
