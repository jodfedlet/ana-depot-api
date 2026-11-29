package com.anadepot.infra.notification;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

interface NotificationDeliveryJpaRepository extends JpaRepository<NotificationDeliveryEntity, UUID> {

	List<NotificationDeliveryEntity> findByNotificationIdOrderByOccurredAtAsc(UUID notificationId);
}
