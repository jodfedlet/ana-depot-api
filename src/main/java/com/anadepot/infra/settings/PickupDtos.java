package com.anadepot.infra.settings;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Wire shapes for the pickup configuration (also the stored JSON and the reservation snapshot). Localized texts are
 * {@code {"fr": "...", "ht": "..."}}; responses always carry both keys (empty string when not written yet) to match the storefront's LText.
 */
final class PickupDtos {

	private PickupDtos() {
	}

	record ScheduleDto(int day, boolean open, @Size(max = 5) String from, @Size(max = 5) String to) {
	}

	record LocationDto(@Size(max = 200) String storeName, @Size(max = 300) String addressLine, @Size(max = 120) String city, @Size(max = 120) String region,
			@Size(max = 2) String country, @Size(max = 20) String postalCode, @Size(max = 40) String phone, @Size(max = 254) String email,
			Map<String, String> additionalLocationInfo, @Valid @Size(max = 7) List<ScheduleDto> schedule, Map<String, String> closureInfo) {
	}

	record InstructionsDto(Map<String, String> general, Map<String, String> contact, Map<String, String> accepted, Map<String, String> ready, Map<String, String> policy) {
	}

	/**
	 * Admin view/edit. {@code version}: null = never saved; PUT must echo the version that was loaded. {@code holdPeriodDays}: the store's own number (null = none set);
	 * {@code effectiveHoldPeriodDays}: what is actually applied to a newly ready reservation (the store's number, else the approved default, D6). Read-only: ignored on PUT.
	 */
	record PickupSettingsDto(boolean enabled, Map<String, String> unavailableMessage, @Valid LocationDto location, @Valid InstructionsDto instructions,
			Integer holdPeriodDays, Integer effectiveHoldPeriodDays, Long version, Instant updatedAt, String updatedBy, Boolean openingHoursAreDefault) {
	}

	/**
	 * Public view. {@code available} includes the address. {@code not_configured} still includes the store name, hours and instructions
	 * when they exist, and leaves the address empty until the owner enters one. {@code disabled} is only the public message.
	 * {@code openingHoursAreDefault} is true when the hours are the built-in proposal, not hours the owner saved.
	 */
	record PublicPickupResponse(String status, Map<String, String> unavailableMessage, PublicLocationDto location, InstructionsDto instructions, boolean openingHoursAreDefault) {
	}

	/**
	 * The location as the public may see it. {@code phone} and {@code email} are left out of the JSON entirely (not even a null key) unless the owner approved them
	 * as public business information ({@code ana.pickup.public-contact}); staff read them from {@link PickupSettingsDto}.
	 */
	record PublicLocationDto(String storeName, String addressLine, String city, String region, String country, String postalCode,
			@JsonInclude(JsonInclude.Include.NON_NULL) String phone, @JsonInclude(JsonInclude.Include.NON_NULL) String email,
			Map<String, String> additionalLocationInfo, List<ScheduleDto> schedule, Map<String, String> closureInfo) {
	}

	/** What is frozen on a reservation. */
	record SnapshotDto(LocationDto location, InstructionsDto instructions, Instant capturedAt, String origin) {
	}
}
