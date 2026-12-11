package com.anadepot.infra.delivery;

import com.anadepot.core.shared.money.SupportedCurrency;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.util.UUID;

@Entity
@Table(name = "delivery_zone_rates")
class DeliveryZoneRateEntity {

	@Id
	UUID id;
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "zone_id")
	DeliveryZoneEntity zone;
	@Enumerated(EnumType.STRING)
	SupportedCurrency currency;
	BigDecimal fee;
	BigDecimal minimumOrder;

	protected DeliveryZoneRateEntity() {
	}
}
