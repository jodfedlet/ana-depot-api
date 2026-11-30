package com.anadepot.core.payment.model;

/** What a staff alert says. The text is translated by the web application (French and Haitian Creole) from this code and the reference. */
public enum StaffAlertType {
	/** A reservation is waiting for review. */
	RESERVATION_NEW(StaffAlert.Audience.RESERVATIONS),
	/** A reservation was placed with MonCash or NatCash: the customer will pay outside the platform and send a receipt. */
	PAYMENT_REQUIRED(StaffAlert.Audience.PAYMENTS_VERIFY),
	/** A first receipt is waiting for verification. */
	RECEIPT_SUBMITTED(StaffAlert.Audience.PAYMENTS_VERIFY),
	/** The customer sent a corrected receipt after a rejection or a resubmission request. */
	RECEIPT_RESUBMITTED(StaffAlert.Audience.PAYMENTS_VERIFY),
	/** The reservation ended while a receipt waited for a decision or after a payment was confirmed: staff must decide / reimburse outside the platform. */
	PAYMENT_NEEDS_ATTENTION(StaffAlert.Audience.PAYMENTS_VERIFY),
	/** The customer cancelled their own reservation. */
	RESERVATION_CANCELLED_BY_CUSTOMER(StaffAlert.Audience.RESERVATIONS);

	private final StaffAlert.Audience audience;

	StaffAlertType(StaffAlert.Audience audience) {
		this.audience = audience;
	}

	public StaffAlert.Audience audience() {
		return audience;
	}
}
