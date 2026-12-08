package com.anadepot.infra.settings;

import com.anadepot.core.settings.service.StoreSettingsService;
import java.util.Locale;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public pickup information. A fully configured store returns the address. A store that is not ready for reservations still returns the
 * store name, the hours and the customer instructions (defaults when the owner has not written them); the address stays empty until the owner enters it.
 * A DISABLED store returns only its status and the owner's public message: no location and no instructions (docs/api.md; pickup is not offered).
 * The store's phone and e-mail are published only when the owner approved them as public ({@link PickupPublicProperties}); otherwise they are null.
 */
@RestController
@RequestMapping("/api/v1/store/pickup")
class StorePickupController {

	private final StoreSettingsService settings;
	private final PickupPublicProperties publication;

	StorePickupController(StoreSettingsService settings, PickupPublicProperties publication) {
		this.settings = settings;
		this.publication = publication;
	}

	@GetMapping
	PickupDtos.PublicPickupResponse get() {
		var s = settings.getPickup();
		var status = s.availability();
		var statusText = status.name().toLowerCase(Locale.ROOT);
		var hoursDefault = com.anadepot.core.settings.model.StoreDefaults.openingHoursAreDefault(s);
		return switch (status) {
			case AVAILABLE -> new PickupDtos.PublicPickupResponse(statusText, null, publicLocation(PickupMapper.dto(s.location()), publication.publicContact()), PickupMapper.dto(s.instructions()), hoursDefault);
			case DISABLED -> new PickupDtos.PublicPickupResponse(statusText, PickupMapper.text(s.unavailableMessage()), null, null, hoursDefault);
			case NOT_CONFIGURED -> new PickupDtos.PublicPickupResponse(statusText, null, publicLocation(PickupMapper.dto(s.location()), publication.publicContact()), PickupMapper.dto(s.instructions()), hoursDefault);
		};
	}

	/** The location as the public may see it: the phone and e-mail only when the owner approved them as public business information. */
	static PickupDtos.PublicLocationDto publicLocation(PickupDtos.LocationDto l, boolean contactApproved) {
		if (l == null) {
			return null;
		}
		return new PickupDtos.PublicLocationDto(l.storeName(), l.addressLine(), l.city(), l.region(), l.country(), l.postalCode(),
				contactApproved ? l.phone() : null, contactApproved ? l.email() : null, l.additionalLocationInfo(), l.schedule(), l.closureInfo());
	}
}
