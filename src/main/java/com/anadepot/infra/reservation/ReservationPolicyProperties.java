package com.anadepot.infra.reservation;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * A reservation that became READY is held for {@code defaultHoldDays} (three: D6, owner-approved) unless the store's pickup settings name another number of days; the customer is reminded
 * {@code reminderLead} before the deadline; a background job checks every {@code expiryInterval}.
 */
@ConfigurationProperties(prefix = "ana.reservation")
public record ReservationPolicyProperties(@DefaultValue("3") int defaultHoldDays, @DefaultValue("24h") Duration reminderLead, @DefaultValue("5m") Duration expiryInterval,
		@DefaultValue("true") boolean expiryEnabled, @DefaultValue("48h") Duration pendingReviewTtl, @DefaultValue("5") int guestMaxUnits,
		@DefaultValue("2") int guestMaxPending, @DefaultValue("100") int customerMaxUnits, @DefaultValue("5") int customerMaxPending, @DefaultValue("1000") int maxUnitsPerOrder) {
}
