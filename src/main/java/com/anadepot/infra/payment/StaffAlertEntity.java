package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.StaffAlert;
import com.anadepot.core.payment.model.StaffAlertType;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "staff_alerts")
class StaffAlertEntity extends com.anadepot.infra.persistence.InsertOnlyEntity<UUID> {

	@Id
	UUID id;
	String dedupeKey;
	@Enumerated(EnumType.STRING)
	StaffAlertType type;
	@Enumerated(EnumType.STRING)
	StaffAlert.Audience audience;
	UUID reservationId;
	UUID manualPaymentId;
	String reference;
	Instant createdAt;
	Instant acknowledgedAt;
	UUID acknowledgedBy;

	protected StaffAlertEntity() {
	}

	@Override
	public UUID getId() {
		return id;
	}
}
