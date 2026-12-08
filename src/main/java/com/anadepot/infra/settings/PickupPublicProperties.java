package com.anadepot.infra.settings;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * What the PUBLIC pickup endpoint may publish about the store's contact.
 * {@code publicContact}: the phone number and e-mail address entered in the pickup settings are published by {@code GET /store/pickup} ONLY when the
 * owner has approved them as public business information ({@code ANA_PICKUP_PUBLIC_CONTACT=true}). Default false: privacy first. Staff still see and
 * edit them, and each reservation's own pickup snapshot is unchanged (docs/api.md, "Pickup").
 */
@ConfigurationProperties(prefix = "ana.pickup")
public record PickupPublicProperties(@DefaultValue("false") boolean publicContact) {
}
