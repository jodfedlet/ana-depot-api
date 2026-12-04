package com.anadepot.infra.payment;

import com.anadepot.core.catalog.model.UploadStatus;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "receipt_upload_intents")
class ReceiptUploadEntity extends com.anadepot.infra.persistence.InsertOnlyEntity<UUID> {

	@Id
	UUID id;
	UUID manualPaymentId;
	UUID reservationId;
	String stagingKey;
	String declaredContentType;
	long declaredSize;
	@Enumerated(EnumType.STRING)
	UploadStatus status;
	Instant expiresAt;
	UUID receiptId;
	Instant createdAt;
	Instant completedAt;
	Instant temporaryDeletedAt;

	protected ReceiptUploadEntity() {
	}

	@Override
	public UUID getId() {
		return id;
	}
}
