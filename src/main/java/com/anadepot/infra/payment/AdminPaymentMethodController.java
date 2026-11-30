package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.model.PaymentMethodSetting;
import com.anadepot.core.payment.service.PaymentMethodSettingsService;
import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import com.anadepot.infra.security.Actors;
import com.anadepot.infra.web.QueryParams;
import java.time.Instant;
import java.util.List;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * MonCash and NatCash configuration ({@code /api/v1/admin/settings/payment-methods}, Owner: SETTINGS_MANAGE). The recipient numbers appear ONLY here and in the instructions of the
 * customer's own payment: the public payment-options endpoint lists method names, never numbers.
 */
@RestController
@RequestMapping("/api/v1/admin/settings/payment-methods")
class AdminPaymentMethodController {

	record MethodDto(String method, String phone, boolean enabled, boolean available, long version, Instant updatedAt) {
		static MethodDto of(PaymentMethodSetting s, boolean receiptsReady) {
			return new MethodDto(s.method().name(), s.phone(), s.enabled(), s.available() && receiptsReady, s.version(), s.updatedAt());
		}
	}

	record Response(boolean receiptStorageConfigured, List<MethodDto> methods) {
	}

	/** {@code phone} blank = keep the stored number. */
	record SaveRequest(String phone, Boolean enabled, Long version) {
	}

	private final PaymentMethodSettingsService settings;

	AdminPaymentMethodController(PaymentMethodSettingsService settings) {
		this.settings = settings;
	}

	@GetMapping
	Response list() {
		return response();
	}

	@PutMapping("/{method}")
	MethodDto save(@PathVariable String method, @RequestBody SaveRequest body, Authentication authentication) {
		var m = manual(method);
		if (body == null || body.enabled() == null) {
			throw new FieldValidationException(List.of(new FieldIssue("enabled", "required")));
		}
		var saved = settings.save(m, body.phone(), body.enabled(), body.version() == null ? 0 : body.version(), Actors.staff(authentication));
		return MethodDto.of(saved, settings.receiptStorageConfigured());
	}

	/** Removes the number and disables the method. Payments already issued keep the number their customer was shown. */
	@DeleteMapping("/{method}")
	MethodDto clear(@PathVariable String method, @RequestParam(defaultValue = "0") long version, Authentication authentication) {
		return MethodDto.of(settings.clear(manual(method), version, Actors.staff(authentication)), settings.receiptStorageConfigured());
	}

	private Response response() {
		var ready = settings.receiptStorageConfigured();
		return new Response(ready, settings.list().stream().map(s -> MethodDto.of(s, ready)).toList());
	}

	private static PaymentMethod manual(String method) {
		var parsed = QueryParams.enumOf(PaymentMethod.class, method == null ? null : method.toUpperCase(java.util.Locale.ROOT), "method");
		if (parsed == null || !parsed.isManual()) {
			throw new FieldValidationException(List.of(new FieldIssue("method", "invalid")));
		}
		return parsed;
	}
}
