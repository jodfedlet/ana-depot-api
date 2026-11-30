package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.PaymentMethod;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payment_method_settings")
class PaymentMethodSettingEntity extends com.anadepot.infra.persistence.InsertOnlyEntity<PaymentMethod> {

	@Id
	@Enumerated(EnumType.STRING)
	@jakarta.persistence.Column(name = "method")
	PaymentMethod method;
	String recipientPhone;
	boolean enabled;
	@Version
	long version;
	UUID updatedBy;
	Instant updatedAt;

	protected PaymentMethodSettingEntity() {
	}

	@Override
	public PaymentMethod getId() {
		return method;
	}
}
