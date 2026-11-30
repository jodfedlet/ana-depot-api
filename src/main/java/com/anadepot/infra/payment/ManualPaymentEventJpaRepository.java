package com.anadepot.infra.payment;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface ManualPaymentEventJpaRepository extends JpaRepository<ManualPaymentEventEntity, UUID> {

	List<ManualPaymentEventEntity> findByManualPaymentIdOrderByCreatedAtAscIdAsc(UUID manualPaymentId);
}
