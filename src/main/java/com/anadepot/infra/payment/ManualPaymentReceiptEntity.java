package com.anadepot.infra.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "manual_payment_receipts")
class ManualPaymentReceiptEntity extends com.anadepot.infra.persistence.InsertOnlyEntity<UUID> {

	@Id
	UUID id;
	UUID manualPaymentId;
	int sequence;
	String storageKey;
	String contentType;
	long sizeBytes;
	String sha256;
	Instant submittedAt;
	String submittedByKind;
	UUID submittedByUserId;

	protected ManualPaymentReceiptEntity() {
	}

	@Override
	public UUID getId() {
		return id;
	}
}
