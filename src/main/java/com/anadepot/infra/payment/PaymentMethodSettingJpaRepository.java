package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.PaymentMethod;
import org.springframework.data.jpa.repository.JpaRepository;

interface PaymentMethodSettingJpaRepository extends JpaRepository<PaymentMethodSettingEntity, PaymentMethod> {
}
