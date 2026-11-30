package com.anadepot.infra.payment;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface ManualPaymentJpaRepository extends JpaRepository<ManualPaymentEntity, UUID> {

	/** Row lock: serialises a receipt and a staff decision (or two staff decisions) on the same payment. Always taken after the reservation lock. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select m from ManualPaymentEntity m where m.id = :id")
	Optional<ManualPaymentEntity> lockById(UUID id);

	List<ManualPaymentEntity> findByReservationIdOrderByCreatedAtDesc(UUID reservationId);

	@Query("select count(m) from ManualPaymentEntity m where m.status in (com.anadepot.core.payment.model.ManualPaymentStatus.RECEIPT_SUBMITTED, com.anadepot.core.payment.model.ManualPaymentStatus.UNDER_REVIEW)")
	long countAwaitingDecision();
}
