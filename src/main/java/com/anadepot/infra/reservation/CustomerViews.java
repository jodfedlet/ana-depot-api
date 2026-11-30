package com.anadepot.infra.reservation;

import com.anadepot.core.payment.service.PaymentAdminService;
import com.anadepot.core.reservation.model.Reservation;
import org.springframework.stereotype.Component;

/** Builds the customer's view of ONE reservation including its payment history (the list pages stay light: no per-row payment query). */
@Component
public class CustomerViews {

	private final PaymentAdminService payments;
	private final com.anadepot.core.payment.repository.ManualPaymentRepository manualPayments;

	CustomerViews(PaymentAdminService payments, com.anadepot.core.payment.repository.ManualPaymentRepository manualPayments) {
		this.payments = payments;
		this.manualPayments = manualPayments;
	}

	public CustomerReservationView detail(Reservation r) {
		var lines = payments.forReservation(r.id()).stream()
				.map(v -> new CustomerReservationView.PaymentLine(v.payment().amount().currency().name(), v.payment().amount().amount().toPlainString(), v.payment().method().name(),
						v.payment().receivedAt(), v.reversed()))
				.toList();
		var manual = manualPayments.findByReservation(r.id()).map(m -> new CustomerReservationView.ManualPaymentSummary(m.method().name(), m.status().name(),
				m.expected().amount().toPlainString(), m.expected().currency().name())).orElse(null);
		return CustomerReservationView.of(r, lines).withManualPayment(manual);
	}
}
