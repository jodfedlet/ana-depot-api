package com.anadepot.infra.delivery;

import com.anadepot.core.delivery.model.HaitiDepartment;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.util.UUID;

@Entity
@Table(name = "delivery_zone_areas")
class DeliveryZoneAreaEntity {

	@Id
	UUID id;
	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "zone_id")
	DeliveryZoneEntity zone;
	int position;
	@Enumerated(EnumType.STRING)
	HaitiDepartment department;
	/** The commune's identifier in the administrative dataset; null for an area typed before V33. */
	String communeId;
	String commune;
	String locality;

	protected DeliveryZoneAreaEntity() {
	}
}
