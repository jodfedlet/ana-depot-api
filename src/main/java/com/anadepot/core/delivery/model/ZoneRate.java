package com.anadepot.core.delivery.model;

import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.money.Money;

/** The delivery price of a zone in ONE currency: a fee (zero = free delivery, chosen explicitly) and an optional minimum order. Nothing is ever converted. */
public record ZoneRate(Money fee, Money minimumOrder) {

	public ZoneRate {
		if (fee == null || fee.isNegative()) {
			throw new DomainRuleViolation("rate_invalid", "A delivery fee is zero or more");
		}
		if (minimumOrder != null && (!minimumOrder.isPositive() || minimumOrder.currency() != fee.currency())) {
			throw new DomainRuleViolation("rate_invalid", "A minimum order is more than zero, in the same currency as the fee");
		}
	}
}
