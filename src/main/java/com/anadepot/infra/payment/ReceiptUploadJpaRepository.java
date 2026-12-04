package com.anadepot.infra.payment;

import com.anadepot.core.catalog.model.UploadStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface ReceiptUploadJpaRepository extends JpaRepository<ReceiptUploadEntity, UUID> {

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select u from ReceiptUploadEntity u where u.id = :id")
	Optional<ReceiptUploadEntity> lockById(UUID id);

	List<ReceiptUploadEntity> findByStatusAndExpiresAtBefore(UploadStatus status, Instant cutoff);

	List<ReceiptUploadEntity> findByStatusNotAndTemporaryDeletedAtIsNullAndExpiresAtBefore(UploadStatus status, Instant cutoff);
}
