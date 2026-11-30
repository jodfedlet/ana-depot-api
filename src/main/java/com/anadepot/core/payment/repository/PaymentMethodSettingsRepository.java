package com.anadepot.core.payment.repository;

import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.model.PaymentMethodSetting;
import java.util.List;
import java.util.Optional;

public interface PaymentMethodSettingsRepository {

	/** Both manual methods, configured or not (an unconfigured method is {@link PaymentMethodSetting#unconfigured}). */
	List<PaymentMethodSetting> all();

	Optional<PaymentMethodSetting> find(PaymentMethod method);

	/** Insert or update with the optimistic version the editor loaded ({@code concurrent_update} when it changed meanwhile). */
	PaymentMethodSetting save(PaymentMethodSetting setting, long expectedVersion);
}
