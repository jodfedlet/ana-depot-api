package com.anadepot.core.settings.service;

import com.anadepot.core.settings.model.CheckoutSettings;
import com.anadepot.core.shared.Actor;

public interface CheckoutSettingsService {

	CheckoutSettings get();

	CheckoutSettings save(CheckoutSettings settings, Long expectedVersion, Actor actor);
}
