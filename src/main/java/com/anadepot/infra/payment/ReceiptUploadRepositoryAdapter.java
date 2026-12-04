package com.anadepot.infra.payment;

import com.anadepot.core.catalog.model.UploadStatus;
import com.anadepot.core.payment.model.ReceiptUploadIntent;
import com.anadepot.core.payment.repository.ReceiptUploadRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
class ReceiptUploadRepositoryAdapter implements ReceiptUploadRepository {

	private final ReceiptUploadJpaRepository jpa;

	ReceiptUploadRepositoryAdapter(ReceiptUploadJpaRepository jpa) {
		this.jpa = jpa;
	}

	@Override
	public ReceiptUploadIntent save(ReceiptUploadIntent i) {
		var e = jpa.findById(i.id()).orElseGet(ReceiptUploadEntity::new);
		e.id = i.id();
		e.manualPaymentId = i.manualPaymentId();
		e.reservationId = i.reservationId();
		e.stagingKey = i.stagingKey();
		e.declaredContentType = i.declaredContentType();
		e.declaredSize = i.declaredSize();
		e.status = i.status();
		e.expiresAt = i.expiresAt();
		e.receiptId = i.receiptId();
		e.createdAt = i.createdAt();
		e.completedAt = i.completedAt();
		return toDomain(jpa.saveAndFlush(e));
	}

	@Override
	public Optional<ReceiptUploadIntent> findById(UUID id) {
		return jpa.findById(id).map(ReceiptUploadRepositoryAdapter::toDomain);
	}

	@Override
	public Optional<ReceiptUploadIntent> findByIdForUpdate(UUID id) {
		return jpa.lockById(id).map(ReceiptUploadRepositoryAdapter::toDomain);
	}

	@Override
	public List<ReceiptUploadIntent> findStaleRequested(Instant cutoff) {
		return jpa.findByStatusAndExpiresAtBefore(UploadStatus.REQUESTED, cutoff).stream().map(ReceiptUploadRepositoryAdapter::toDomain).toList();
	}

	@Override
	public List<ReceiptUploadIntent> findUndeletedTemporaries(Instant cutoff) {
		return jpa.findByStatusNotAndTemporaryDeletedAtIsNullAndExpiresAtBefore(UploadStatus.REQUESTED, cutoff).stream().map(ReceiptUploadRepositoryAdapter::toDomain).toList();
	}

	@Override
	public void markTemporaryDeleted(UUID id, Instant at) {
		jpa.findById(id).ifPresent(e -> e.temporaryDeletedAt = at);
	}

	private static ReceiptUploadIntent toDomain(ReceiptUploadEntity e) {
		return new ReceiptUploadIntent(e.id, e.manualPaymentId, e.reservationId, e.stagingKey, e.declaredContentType, e.declaredSize, e.status, e.expiresAt, e.receiptId, e.createdAt, e.completedAt);
	}
}
