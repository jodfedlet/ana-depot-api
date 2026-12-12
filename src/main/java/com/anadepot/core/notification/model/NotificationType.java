package com.anadepot.core.notification.model;

/**
 * The event catalog of customer e-mails. Each value is emitted by exactly one backend business operation (docs/notifications.md). Authentication e-mails (address verification,
 * password recovery) are deliberately absent: Supabase Auth owns them and this application never duplicates them.
 */
public enum NotificationType {
	RESERVATION_SUBMITTED("reservation-submitted"),
	RESERVATION_CONFIRMED("reservation-confirmed"),
	RESERVATION_REJECTED("reservation-rejected"),
	/** Staff started preparing the order (optional step between confirmed and ready). */
	RESERVATION_PREPARING("reservation-preparing"),
	RESERVATION_READY_FOR_PICKUP("reservation-ready"),
	RESERVATION_COLLECTED("reservation-collected"),
	/** A delivery order left with the driver. */
	RESERVATION_OUT_FOR_DELIVERY("reservation-out-for-delivery"),
	/** A delivery attempt failed: the order is back at the store and the customer must contact it. The staff reason is never in the message. */
	RESERVATION_DELIVERY_FAILED("reservation-delivery-failed"),
	RESERVATION_CANCELLED("reservation-cancelled"),
	RESERVATION_EXPIRED("reservation-expired"),
	/** D6: a ready reservation will expire soon if it is not collected (sent once, ahead of the pickup deadline). */
	RESERVATION_EXPIRING("reservation-expiring"),
	/** D7: confirmation to the customer that THEY cancelled their reservation online. */
	RESERVATION_CANCELLED_BY_CUSTOMER("reservation-cancelled-by-customer"),
	/** A payment was RECORDED in the ledger (cash at pickup, or a verified Stripe payment): never emitted for an unconfirmed payment. */
	PAYMENT_RECEIVED("payment-received"),
	/** A hosted checkout ended as FAILED according to a verified provider event. */
	PAYMENT_FAILED("payment-failed"),
	/** A hosted checkout session expired according to a verified provider event. */
	CHECKOUT_EXPIRED("checkout-expired"),
	/** MonCash / NatCash: the customer chose to pay outside the platform; this tells them where, how much and how to send the receipt. Payment CONFIRMED is {@link #PAYMENT_RECEIVED}. */
	MANUAL_PAYMENT_INSTRUCTIONS("manual-payment-instructions"),
	/** A receipt was received. It says the payment is NOT confirmed yet. */
	MANUAL_PAYMENT_RECEIPT_SUBMITTED("manual-payment-receipt"),
	/** Staff took the receipt for review. */
	MANUAL_PAYMENT_UNDER_REVIEW("manual-payment-review"),
	/** Staff rejected the receipt; the reason is shown. */
	MANUAL_PAYMENT_REJECTED("manual-payment-rejected"),
	/** Staff asked for a corrected receipt; the reason is shown. */
	MANUAL_PAYMENT_RESUBMISSION_REQUESTED("manual-payment-resubmission"),
	/** First sign-in of a person with no staff role (account messages reference the account, not a reservation). */
	CUSTOMER_WELCOME("customer-welcome"),
	/** First sign-in of a Manager or Staff member whose role comes from the identity provider. */
	STAFF_WELCOME("staff-welcome"),
	/** First sign-in of an Owner (provider role "admin"). */
	ADMIN_WELCOME("admin-welcome"),
	/** A person was invited to the application by an administrator (the sign-in link itself is sent by Supabase Auth). */
	ACCOUNT_INVITATION("account-invitation");

	private final String template;

	NotificationType(String template) {
		this.template = template;
	}

	/** Base name of the HTML and plain-text templates (templates/email/{name}.html, templates/email/txt/{name}.txt). */
	public String template() {
		return template;
	}

	/**
	 * Messages the customer must not miss: a decision about their reservation, that it is ready, or that money was received. They keep a longer age limit, bypass the per-address
	 * throttle (only staff or a verified provider event can cause them, so a stranger cannot use them to flood an address) and, when they expire, raise a warning to staff.
	 */
	public boolean important() {
		return switch (this) {
			case RESERVATION_CONFIRMED, RESERVATION_REJECTED, RESERVATION_READY_FOR_PICKUP, RESERVATION_OUT_FOR_DELIVERY, RESERVATION_DELIVERY_FAILED, RESERVATION_CANCELLED, RESERVATION_EXPIRED, RESERVATION_EXPIRING, PAYMENT_RECEIVED, ACCOUNT_INVITATION, MANUAL_PAYMENT_REJECTED, MANUAL_PAYMENT_RESUBMISSION_REQUESTED -> true;
			default -> false;
		};
	}

	/** Messages that a PUBLIC action (a reservation form, a checkout) can cause: the only ones the per-address throttle may hold back. */
	public boolean customerTriggered() {
		return this == RESERVATION_SUBMITTED || this == PAYMENT_FAILED || this == CHECKOUT_EXPIRED || this == MANUAL_PAYMENT_INSTRUCTIONS || this == MANUAL_PAYMENT_RECEIPT_SUBMITTED;
	}

	/** Messages about a person's account (no reservation behind them): the recipient address is read from the account at send time. */
	public boolean isAccount() {
		return this == CUSTOMER_WELCOME || this == STAFF_WELCOME || this == ADMIN_WELCOME || this == ACCOUNT_INVITATION;
	}

	public boolean isPayment() {
		return this == PAYMENT_RECEIVED || this == PAYMENT_FAILED || this == CHECKOUT_EXPIRED;
	}

	/** MonCash / NatCash messages: they reference the manual payment EVENT (attempt id column) and are built from that event and the payment's own snapshot. */
	public boolean isManualPayment() {
		return this == MANUAL_PAYMENT_INSTRUCTIONS || this == MANUAL_PAYMENT_RECEIPT_SUBMITTED || this == MANUAL_PAYMENT_UNDER_REVIEW || this == MANUAL_PAYMENT_REJECTED
				|| this == MANUAL_PAYMENT_RESUBMISSION_REQUESTED;
	}
}
