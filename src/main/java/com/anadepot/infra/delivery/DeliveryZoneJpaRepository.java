package com.anadepot.infra.delivery;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface DeliveryZoneJpaRepository extends JpaRepository<DeliveryZoneEntity, UUID> {
}
