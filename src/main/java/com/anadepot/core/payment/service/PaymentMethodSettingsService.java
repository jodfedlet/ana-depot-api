package com.anadepot.core.payment.service;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.model.PaymentMethodSetting;
import com.anadepot.core.shared.Actor;
import java.util.List;
import java.util.Set;

/** Admin configuration of MonCash and NatCash (independent of each other). */
public interface PaymentMethodSettingsService {

	/** Both methods, configured or not. Staff only: it carries the recipient numbers. */
	List<PaymentMethodSetting> list();

	/** The methods a customer may choose RIGHT NOW: enabled, with a valid number, and with private receipt storage in place. Never carries a number. */
	Set<PaymentMethod> availableMethods();

	/** False when the private receipts bucket is missing: no method can be enabled then, because a customer could not send the receipt. */
	boolean receiptStorageConfigured();

	/**
	 * Saves a method. {@code phone} blank/null keeps the stored number; a given number is validated and normalized ({@code +509XXXXXXXX}, {@code phone_invalid} otherwise).
	 * {@code enabled} without a number is refused ({@code phone_required}), as is enabling while receipts cannot be stored. Optimistic {@code expectedVersion}.
	 * Existing payment requests keep the number they were shown.
	 */
	PaymentMethodSetting save(PaymentMethod method, String phone, boolean enabled, long expectedVersion, Actor actor);

	/** Removes the number and disables the method. Existing payment requests keep the number they were shown. */
	PaymentMethodSetting clear(PaymentMethod method, long expectedVersion, Actor actor);
}
