package com.anadepot.infra.delivery;

import com.anadepot.core.delivery.model.ZoneStatus;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;

@Entity
@Table(name = "delivery_zones")
class DeliveryZoneEntity {

	@Id
	UUID id;
	String name;
	@Enumerated(EnumType.STRING)
	ZoneStatus status;
	Integer minDays;
	Integer maxDays;
	String deliveryDays;
	@Column(columnDefinition = "jsonb")
	@ColumnTransformer(write = "?::jsonb")
	String notes;
	@Version
	Long version;
	Instant createdAt;
	Instant updatedAt;
	UUID updatedBy;
	@OneToMany(mappedBy = "zone", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("position ASC")
	List<DeliveryZoneAreaEntity> areas = new ArrayList<>();
	@OneToMany(mappedBy = "zone", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("currency ASC")
	List<DeliveryZoneRateEntity> rates = new ArrayList<>();

	protected DeliveryZoneEntity() {
	}
}
