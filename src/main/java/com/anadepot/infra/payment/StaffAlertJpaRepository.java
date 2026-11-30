package com.anadepot.infra.payment;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface StaffAlertJpaRepository extends JpaRepository<StaffAlertEntity, UUID> {

	boolean existsByDedupeKey(String dedupeKey);
}
