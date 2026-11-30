package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.ManualPaymentStatus;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.shared.money.SupportedCurrency;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "manual_payments")
class ManualPaymentEntity extends com.anadepot.infra.persistence.InsertOnlyEntity<UUID> {

	@Id
	UUID id;
	UUID reservationId;
	@Enumerated(EnumType.STRING)
	PaymentMethod method;
	@Enumerated(EnumType.STRING)
	SupportedCurrency currency;
	BigDecimal expectedAmount;
	String recipientPhone;
	@Enumerated(EnumType.STRING)
	ManualPaymentStatus status;
	boolean resubmissionAllowed;
	int receiptCount;
	UUID currentReceiptId;
	String reason;
	UUID reviewStartedBy;
	Instant reviewStartedAt;
	UUID decidedBy;
	Instant decidedAt;
	BigDecimal verifiedAmount;
	@Enumerated(EnumType.STRING)
	SupportedCurrency verifiedCurrency;
	UUID ledgerPaymentId;
	boolean requiresAttention;
	String attentionReason;
	@Version
	long version;
	Instant createdAt;
	Instant updatedAt;

	protected ManualPaymentEntity() {
	}

	@Override
	public UUID getId() {
		return id;
	}
}
