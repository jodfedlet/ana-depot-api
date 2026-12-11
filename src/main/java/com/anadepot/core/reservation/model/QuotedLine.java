package com.anadepot.core.reservation.model;

import com.anadepot.core.catalog.model.PricingKind;
import com.anadepot.core.shared.money.Money;
import java.util.UUID;

/** One priced line of a quote. */
public record QuotedLine(UUID productId, UUID variantId, int quantity, Money unitPrice, PricingKind pricingKind, Money lineTotal) {
}
