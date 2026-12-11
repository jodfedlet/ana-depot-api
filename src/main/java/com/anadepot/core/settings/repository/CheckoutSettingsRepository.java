package com.anadepot.core.settings.repository;

import com.anadepot.core.settings.model.CheckoutSettings;
import java.util.Optional;

public interface CheckoutSettingsRepository {

	Optional<CheckoutSettings> find();

	/** 409 {@code concurrent_update} when {@code expectedVersion} is not the stored one (null = nothing stored yet). */
	CheckoutSettings save(CheckoutSettings settings, Long expectedVersion);
}
