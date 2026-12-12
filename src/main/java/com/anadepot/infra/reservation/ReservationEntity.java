package com.anadepot.infra.reservation;

import com.anadepot.core.delivery.model.HaitiDepartment;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.reservation.model.FulfillmentMethod;
import com.anadepot.core.reservation.model.ReservationStatus;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;

@Entity
@Table(name = "reservations")
class ReservationEntity {

	@Id
	UUID id;
	String reference;
	@Enumerated(EnumType.STRING)
	ReservationStatus status;
	String locale;
	UUID customerId;
	String contactFirstName;
	String contactLastName;
	String contactDialCode;
	String contactPhone;
	String contactEmail;
	@Column(columnDefinition = "jsonb")
	@ColumnTransformer(write = "?::jsonb")
	String pickupSnapshot;
	Instant readyAt;
	Instant expiresAt;
	@Enumerated(EnumType.STRING)
	FulfillmentMethod fulfillmentMethod = FulfillmentMethod.PICKUP;
	@Enumerated(EnumType.STRING)
	PaymentMethod paymentMethod;
	// the delivery promised at ordering time (all null for a pickup order); the fee is in the order's currency
	UUID deliveryZoneId;
	String deliveryZoneName;
	BigDecimal deliveryFee;
	@Enumerated(EnumType.STRING)
	HaitiDepartment deliveryDepartment;
	String deliveryCommune;
	String deliveryLocality;
	String deliveryStreet;
	String deliveryDirections;
	// structured address (V33): ISO country; Haiti = dataset identifiers + names; elsewhere = region/city/district/postal code
	String deliveryCountry;
	String deliveryDepartmentId;
	String deliveryDepartmentName;
	String deliveryCommuneId;
	String deliverySectionId;
	String deliverySectionName;
	String deliveryRegion;
	String deliveryCity;
	String deliveryDistrict;
	String deliveryPostalCode;
	@Column(name = "delivery_address_line2")
	String deliveryAddressLine2;
	String deliveryLandmark;
	String deliveryPhone;
	Integer deliveryMinDays;
	Integer deliveryMaxDays;
	Instant dispatchedAt;
	String termsVersion;
	Instant termsAcceptedAt;
	Instant createdAt;
	Instant updatedAt;
	@Version
	Long version;
	@OneToMany(mappedBy = "reservation", cascade = CascadeType.ALL, orphanRemoval = true)
	List<ReservationTotalEntity> totals = new ArrayList<>();
	@OneToMany(mappedBy = "reservation", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("position ASC")
	List<ReservationLineEntity> lines = new ArrayList<>();
	@OneToMany(mappedBy = "reservation", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("seq ASC")
	List<ReservationStatusHistoryEntity> history = new ArrayList<>();
	@OneToMany(mappedBy = "reservation", cascade = CascadeType.ALL, orphanRemoval = true)
	@OrderBy("createdAt ASC")
	List<ReservationNoteEntity> notes = new ArrayList<>();

	protected ReservationEntity() {
	}
}
