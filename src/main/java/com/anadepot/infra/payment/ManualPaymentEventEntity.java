package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.ManualPaymentEventType;
import com.anadepot.core.payment.model.ManualPaymentStatus;
import com.anadepot.core.shared.money.SupportedCurrency;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "manual_payment_events")
class ManualPaymentEventEntity extends com.anadepot.infra.persistence.InsertOnlyEntity<UUID> {

	@Id
	UUID id;
	UUID manualPaymentId;
	@Enumerated(EnumType.STRING)
	ManualPaymentEventType type;
	@Enumerated(EnumType.STRING)
	ManualPaymentStatus fromStatus;
	@Enumerated(EnumType.STRING)
	ManualPaymentStatus toStatus;
	String actorKind;
	UUID actorUserId;
	String reason;
	UUID receiptId;
	BigDecimal amount;
	@Enumerated(EnumType.STRING)
	SupportedCurrency currency;
	Instant createdAt;

	protected ManualPaymentEventEntity() {
	}

	@Override
	public UUID getId() {
		return id;
	}
}
