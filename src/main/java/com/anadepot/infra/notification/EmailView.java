package com.anadepot.infra.notification;

import java.util.List;

/**
 * Everything a customer e-mail may show, already formatted as text (so a template can only print it, always escaped). There is deliberately NO field for internal notes, staff names,
 * ledger or provider references, the customer's phone number or any free text written by staff: what is not in this type cannot leak into a message.
 */
public record EmailView(String locale, String reference, String firstName, String createdOn, List<Line> lines, List<Total> totals, List<Balance> balances, Pickup pickup,
		String trackUrl, String reasonKey, List<Payment> payments, Payment payment, Attempt attempt, boolean cardAvailable, boolean pickupPayAvailable, Support support,
		String termsUrl, String privacyUrl, String brandName, String expiresOn, String roleKey, String actionUrl, ManualPayment manual, Delivery delivery) {

	/** A reservation or account message without a MonCash / NatCash section. */
	public EmailView(String locale, String reference, String firstName, String createdOn, List<Line> lines, List<Total> totals, List<Balance> balances, Pickup pickup, String trackUrl,
			String reasonKey, List<Payment> payments, Payment payment, Attempt attempt, boolean cardAvailable, boolean pickupPayAvailable, Support support, String termsUrl, String privacyUrl,
			String brandName, String expiresOn, String roleKey, String actionUrl) {
		this(locale, reference, firstName, createdOn, lines, totals, balances, pickup, trackUrl, reasonKey, payments, payment, attempt, cardAvailable, pickupPayAvailable, support, termsUrl,
				privacyUrl, brandName, expiresOn, roleKey, actionUrl, null, null);
	}

	/** The same reservation message with the MonCash / NatCash section of one payment. */
	public EmailView withManual(ManualPayment manual) {
		return new EmailView(locale, reference, firstName, createdOn, lines, totals, balances, pickup, trackUrl, reasonKey, payments, payment, attempt, cardAvailable, pickupPayAvailable, support,
				termsUrl, privacyUrl, brandName, expiresOn, roleKey, actionUrl, manual, delivery);
	}

	/** The same message for a home-delivery order: the delivery address replaces the pickup details. */
	public EmailView withDelivery(Delivery delivery) {
		return new EmailView(locale, reference, firstName, createdOn, lines, totals, balances, pickup, trackUrl, reasonKey, payments, payment, attempt, cardAvailable, pickupPayAvailable, support,
				termsUrl, privacyUrl, brandName, expiresOn, roleKey, actionUrl, manual, delivery);
	}

	/** The message key to print: delivery orders have their own wording where "collect at the store" would be wrong. */
	public String text(String key) {
		return delivery == null ? key : key + ".delivery";
	}

	/** A reservation message: no account fields. */
	public EmailView(String locale, String reference, String firstName, String createdOn, List<Line> lines, List<Total> totals, List<Balance> balances, Pickup pickup, String trackUrl,
			String reasonKey, List<Payment> payments, Payment payment, Attempt attempt, boolean cardAvailable, boolean pickupPayAvailable, Support support, String termsUrl, String privacyUrl,
			String brandName, String expiresOn) {
		this(locale, reference, firstName, createdOn, lines, totals, balances, pickup, trackUrl, reasonKey, payments, payment, attempt, cardAvailable, pickupPayAvailable, support, termsUrl,
				privacyUrl, brandName, expiresOn, null, null);
	}

	/**
	 * An account message (welcome, invitation): no reservation, so no reference (the shared layout then prints the account footer). {@code roleKey}: message key of the person's
	 * role ({@code email.role.OWNER}...), null for a customer; {@code actionUrl}: where to sign in or open the administration, null when the store has no web address configured.
	 */
	public static EmailView account(String locale, String firstName, String roleKey, String actionUrl, Support support, String termsUrl, String privacyUrl, String brandName) {
		return new EmailView(locale, null, firstName, null, List.of(), List.of(), List.of(), null, null, null, List.of(), null, null, false, false, support, termsUrl, privacyUrl, brandName, null,
				roleKey, actionUrl);
	}

	/**
	 * What a MonCash / NatCash message may show: the method (message key), the exact amount due, the number to pay (only the messages that give instructions print it) and the reason the
	 * store gave (only rejection and "send a new receipt" print it). {@code resubmissionAllowed}: whether the customer may still send a receipt.
	 */
	public record ManualPayment(String methodKey, String amount, String recipientPhone, String reason, boolean resubmissionAllowed) {
	}

	/** Where a delivery order goes, as snapshotted on it. {@code payOnDelivery}: the customer chose to pay the driver. */
	public record Delivery(String address, String directions, String fee, Integer minDays, Integer maxDays, boolean payOnDelivery) {
	}

	/** One reservation line as it was snapshotted: name, variant, quantity, selling unit, and the unit price and subtotal in the line's own currency. */
	public record Line(String name, String variant, int quantity, String unit, String unitPrice, String subtotal, String priceKind) {
	}

	/** The total of ONE currency. There is never a combined figure. */
	public record Total(String currency, String amount) {
	}

	public record Balance(String currency, String total, String paid, String due, boolean settled) {
	}

	public record Pickup(String storeName, String address, String phone, String email, List<String> hours, String info, String instructions) {
	}

	/** {@code methodKey}: message key of the payment method (card online / at the store); never described as the other. */
	public record Payment(String currency, String amount, String methodKey, String date) {
	}

	public record Attempt(String currency, String amount) {
	}

	/** Contact details exactly as configured by the store (pickup settings); empty fields stay empty, nothing is invented. */
	public record Support(String email, String phone) {
		public boolean present() {
			return (email != null && !email.isBlank()) || (phone != null && !phone.isBlank());
		}
	}

	@Override
	public String toString() {
		return "EmailView[" + (reference == null ? "account" : reference) + "]";
	}
}
