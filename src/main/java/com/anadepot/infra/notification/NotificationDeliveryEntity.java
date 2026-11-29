package com.anadepot.infra.notification;

import com.anadepot.infra.persistence.InsertOnlyEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** One line of a message's delivery log: an attempt and what it ended in. Never the address, never the body. */
@Entity
@Table(name = "notification_deliveries")
class NotificationDeliveryEntity extends InsertOnlyEntity<UUID> {

	@Id
	UUID id;
	UUID notificationId;
	int attempt;
	String outcome;
	String errorCode;
	Instant occurredAt;

	@Override
	public UUID getId() {
		return id;
	}

	protected NotificationDeliveryEntity() {
	}
}
