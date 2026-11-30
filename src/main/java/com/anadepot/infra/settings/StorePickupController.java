package com.anadepot.infra.settings;

import com.anadepot.core.settings.service.StoreSettingsService;
import java.util.Locale;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public pickup information. A fully configured store returns the address. A store that is not ready for reservations still returns the
 * store name, the hours and the customer instructions (defaults when the owner has not written them). A disabled store returns the same
 * saved facts plus the owner's message, so customers still see the address; new reservations stay blocked. The address and phone stay empty until the owner enters them.
 */
@RestController
@RequestMapping("/api/v1/store/pickup")
class StorePickupController {

	private final StoreSettingsService settings;

	StorePickupController(StoreSettingsService settings) {
		this.settings = settings;
	}

	@GetMapping
	PickupDtos.PublicPickupResponse get() {
		var s = settings.getPickup();
		var status = s.availability();
		var statusText = status.name().toLowerCase(Locale.ROOT);
		var hoursDefault = com.anadepot.core.settings.model.StoreDefaults.openingHoursAreDefault(s);
		return switch (status) {
			case AVAILABLE -> new PickupDtos.PublicPickupResponse(statusText, null, PickupMapper.dto(s.location()), PickupMapper.dto(s.instructions()), hoursDefault);
			case DISABLED -> new PickupDtos.PublicPickupResponse(statusText, PickupMapper.text(s.unavailableMessage()), PickupMapper.dto(s.location()), PickupMapper.dto(s.instructions()), hoursDefault);
			case NOT_CONFIGURED -> new PickupDtos.PublicPickupResponse(statusText, null, PickupMapper.dto(s.location()), PickupMapper.dto(s.instructions()), hoursDefault);
		};
	}
}
