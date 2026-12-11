package com.anadepot.core.payment.model;

/**
 * Cash at pickup and cash on delivery (both recorded by staff once the money is in hand), Stripe Checkout (posted ONLY from a verified provider event) and MonCash / NatCash: the customer pays OUTSIDE the platform and staff post the money to the
 * ledger only after verifying the receipt ({@code ManualPaymentAdminService.confirm}). No MonCash or NatCash API is called anywhere.
 */
public enum PaymentMethod {
	CASH_AT_PICKUP, CASH_ON_DELIVERY, STRIPE_CHECKOUT, MONCASH, NATCASH;

	/** MonCash and NatCash: paid in an external app, proven by a receipt, posted to the ledger only by a staff verification. */
	public boolean isManual() {
		return this == MONCASH || this == NATCASH;
	}
}
