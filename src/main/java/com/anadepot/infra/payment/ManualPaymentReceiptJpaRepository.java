package com.anadepot.infra.payment;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface ManualPaymentReceiptJpaRepository extends JpaRepository<ManualPaymentReceiptEntity, UUID> {

	List<ManualPaymentReceiptEntity> findByManualPaymentIdOrderBySequenceAsc(UUID manualPaymentId);

	boolean existsByManualPaymentIdAndSha256(UUID manualPaymentId, String sha256);

	long countBySha256AndManualPaymentIdNot(String sha256, UUID manualPaymentId);
}
