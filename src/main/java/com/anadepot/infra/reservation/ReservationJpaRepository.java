package com.anadepot.infra.reservation;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

interface ReservationJpaRepository extends JpaRepository<ReservationEntity, UUID> {

	/** Row lock: serialises concurrent transitions and payments on the same reservation. */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select r from ReservationEntity r where r.id = :id")
	Optional<ReservationEntity> lockById(UUID id);

	Optional<ReservationEntity> findByReference(String reference);

	boolean existsByReference(String reference);

	org.springframework.data.domain.Page<ReservationEntity> findByCustomerIdOrderByCreatedAtDescIdAsc(UUID customerId, org.springframework.data.domain.Pageable pageable);

	@Query("select coalesce(sum(l.quantity), 0) from ReservationLineEntity l where l.reservation.status in ('PENDING_REVIEW', 'CONFIRMED', 'PREPARING', 'READY_FOR_PICKUP') and l.productId = :productId and l.variantId is null")
	long openHeldForProduct(UUID productId);

	@Query("select coalesce(sum(l.quantity), 0) from ReservationLineEntity l where l.reservation.status in ('PENDING_REVIEW', 'CONFIRMED', 'PREPARING', 'READY_FOR_PICKUP') and l.variantId = :variantId")
	long openHeldForVariant(UUID variantId);

	@Query(value = """
			select count(*) from reservations r
			join customers c on c.id = r.customer_id
			where r.status = 'PENDING_REVIEW'
			  and c.auth_user_id is null
			  and r.contact_dial_code = :dial
			  and regexp_replace(r.contact_phone, '[^0-9]', '', 'g') = :phone
			""", nativeQuery = true)
	long countPendingGuest(@org.springframework.data.repository.query.Param("dial") String dial, @org.springframework.data.repository.query.Param("phone") String phone);

	/** Units per (product, variant) held by one guest's orders waiting for review. Native for the same reason as {@link #countPendingGuest}: the phone is compared on its digits. */
	@Query(value = """
			select l.product_id, l.variant_id, sum(l.quantity) from reservation_lines l
			join reservations r on r.id = l.reservation_id
			join customers c on c.id = r.customer_id
			where r.status = 'PENDING_REVIEW'
			  and c.auth_user_id is null
			  and r.contact_dial_code = :dial
			  and regexp_replace(r.contact_phone, '[^0-9]', '', 'g') = :phone
			group by l.product_id, l.variant_id
			""", nativeQuery = true)
	java.util.List<Object[]> pendingGuestUnits(@org.springframework.data.repository.query.Param("dial") String dial, @org.springframework.data.repository.query.Param("phone") String phone);

	@Query("""
			select count(r) from ReservationEntity r, CustomerEntity c
			where c.id = r.customerId and c.authUserId = :authUserId and r.status = 'PENDING_REVIEW'
			""")
	long countPendingAccount(@org.springframework.data.repository.query.Param("authUserId") UUID authUserId);

	@Query("""
			select l.productId, l.variantId, sum(l.quantity) from ReservationLineEntity l, CustomerEntity c
			where c.id = l.reservation.customerId and c.authUserId = :authUserId and l.reservation.status = 'PENDING_REVIEW'
			group by l.productId, l.variantId
			""")
	java.util.List<Object[]> pendingAccountUnits(@org.springframework.data.repository.query.Param("authUserId") UUID authUserId);

	// an order the customer already paid something on is never dropped by the system: staff decide
	@Query("select r.id from ReservationEntity r where r.status = 'PENDING_REVIEW' and r.createdAt <= :cutoff and not exists (select 1 from ReservationTotalEntity t where t.reservation = r and t.paidAmount > 0) order by r.createdAt")
	java.util.List<java.util.UUID> pendingPastReview(@org.springframework.data.repository.query.Param("cutoff") java.time.Instant cutoff, org.springframework.data.domain.Pageable page);

	@Query("select r.id from ReservationEntity r where r.status = 'READY_FOR_PICKUP' and r.expiresAt is not null and r.expiresAt <= :now order by r.expiresAt")
	java.util.List<java.util.UUID> readyPastDeadline(@org.springframework.data.repository.query.Param("now") java.time.Instant now, org.springframework.data.domain.Pageable page);

	@Query("""
			select r.id from ReservationEntity r
			where r.status = 'READY_FOR_PICKUP' and r.expiresAt is not null and r.expiresAt > :now and r.expiresAt <= :cutoff
			and not exists (select 1 from NotificationEntity n where n.reservationId = r.id and n.type = 'RESERVATION_EXPIRING')
			order by r.expiresAt
			""")
	java.util.List<java.util.UUID> readyNeedingReminder(@org.springframework.data.repository.query.Param("now") java.time.Instant now, @org.springframework.data.repository.query.Param("cutoff") java.time.Instant cutoff, org.springframework.data.domain.Pageable page);
}
