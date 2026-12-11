package com.anadepot.infra.settings;

import com.anadepot.core.payment.service.CheckoutGateway;
import com.anadepot.core.payment.service.OnlinePaymentService;
import com.anadepot.core.settings.model.CheckoutSettings;
import com.anadepot.core.settings.service.CheckoutSettingsService;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.infra.security.Actors;
import java.time.Instant;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Home delivery on or off, the cash payments the store accepts and the card switch. The card PROVIDER is configured by the server's environment; its state is only reported here. */
@RestController
@RequestMapping("/api/v1/admin/settings/checkout")
class AdminCheckoutSettingsController {

	private final CheckoutSettingsService settings;
	private final OnlinePaymentService online;

	AdminCheckoutSettingsController(CheckoutSettingsService settings, OnlinePaymentService online) {
		this.settings = settings;
		this.online = online;
	}

	/** {@code cardPayments} may be left out: it then stays as it is. */
	record Request(Boolean deliveryEnabled, Boolean cashAtPickup, Boolean cashOnDelivery, Boolean cardPayments, Long version) {
	}

	/** {@code status}: AVAILABLE | DISABLED | TEMPORARILY_UNAVAILABLE. */
	record Card(String status, List<String> currencies) {
	}

	record View(boolean deliveryEnabled, boolean cashAtPickup, boolean cashOnDelivery, boolean cardPayments, Long version, Instant updatedAt, Card card) {
	}

	@GetMapping
	View get() {
		return view(settings.get());
	}

	@PutMapping
	View save(@RequestBody Request body, Authentication authentication) {
		var issues = new java.util.ArrayList<FieldIssue>();
		if (body == null || body.deliveryEnabled() == null) {
			issues.add(new FieldIssue("deliveryEnabled", "required"));
		}
		if (body == null || body.cashAtPickup() == null) {
			issues.add(new FieldIssue("cashAtPickup", "required"));
		}
		if (body == null || body.cashOnDelivery() == null) {
			issues.add(new FieldIssue("cashOnDelivery", "required"));
		}
		if (!issues.isEmpty()) {
			throw new FieldValidationException(issues);
		}
		var card = body.cardPayments() != null ? body.cardPayments().booleanValue() : settings.get().cardPayments();
		return view(settings.save(new CheckoutSettings(body.deliveryEnabled(), body.cashAtPickup(), body.cashOnDelivery(), card, null, null, null), body.version(), Actors.staff(authentication)));
	}

	private View view(CheckoutSettings s) {
		var availability = online.providerAvailability();
		var currencies = availability == CheckoutGateway.Availability.AVAILABLE ? online.providerCurrencies().stream().map(Enum::name).sorted().toList() : List.<String>of();
		return new View(s.deliveryEnabled(), s.cashAtPickup(), s.cashOnDelivery(), s.cardPayments(), s.version(), s.updatedAt(), new Card(availability.name(), currencies));
	}
}
