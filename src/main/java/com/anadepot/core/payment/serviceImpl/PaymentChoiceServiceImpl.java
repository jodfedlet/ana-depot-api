package com.anadepot.core.payment.serviceImpl;

import com.anadepot.core.customer.repository.CustomerRepository;
import com.anadepot.core.payment.model.AttemptStatus;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.repository.PaymentAttemptRepository;
import com.anadepot.core.payment.service.CheckoutPaymentRules;
import com.anadepot.core.payment.service.ManualInstructions;
import com.anadepot.core.payment.service.OnlinePaymentService.ReservationAccess;
import com.anadepot.core.payment.service.PaymentChoiceService;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.reservation.repository.ReservationRepository;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.core.shared.TransactionBoundary;
import java.util.Locale;
import java.util.Map;

public class PaymentChoiceServiceImpl implements PaymentChoiceService {

	private final ReservationRepository reservations;
	private final CustomerRepository customers;
	private final PaymentAttemptRepository attempts;
	private final CheckoutPaymentRules rules;
	private final ManualInstructions manual;
	private final AuditRecorder audit;
	private final TransactionBoundary tx;

	public PaymentChoiceServiceImpl(ReservationRepository reservations, CustomerRepository customers, PaymentAttemptRepository attempts, CheckoutPaymentRules rules,
			ManualInstructions manual, AuditRecorder audit, TransactionBoundary tx) {
		this.reservations = reservations;
		this.customers = customers;
		this.attempts = attempts;
		this.rules = rules;
		this.manual = manual;
		this.audit = audit;
		this.tx = tx;
	}

	@Override
	public Reservation choose(ReservationAccess access, PaymentMethod method, Actor actor) {
		var found = authorize(access);
		// outside the lock: asking the provider whether it can charge may be a network call
		var currency = found.totals().currencies().iterator().next();
		if (method == null || !rules.offered(method, found.fulfillmentMethod(), currency)) {
			throw new DomainRuleViolation("payment_method_unavailable", "This payment method is not available");
		}
		return tx.inTransaction(() -> {
			var order = reservations.findByIdForUpdate(found.id()).orElseThrow(() -> new NotFoundException("Reservation", found.id()));
			if (order.paymentMethod() == method) {
				return order;
			}
			if (attempts.findOpen(order.id(), currency.name()).filter(a -> a.status() == AttemptStatus.PROCESSING).isPresent()) {
				throw new DomainRuleViolation("payment_in_progress", "A payment is being processed by the provider");
			}
			manual.requireReplaceable(order.id());
			var previous = order.paymentMethod();
			order.changePaymentMethod(method);
			var saved = reservations.save(order);
			manual.replace(saved, method, actor);
			audit.record(AuditEvent.of("ORDER_PAYMENT_METHOD_CHANGED", "reservation", saved.id(), actor,
					previous == null ? Map.of() : Map.of("paymentMethod", previous.name()), Map.of("paymentMethod", method.name(), "reference", saved.reference()), null));
			return saved;
		});
	}

	private Reservation authorize(ReservationAccess access) {
		var reference = access.reference() == null ? "" : access.reference().strip().toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
		return reservations.findByReference(reference).filter(r -> owns(r, access))
				.orElseThrow(() -> NotFoundException.withCode("reservation_not_found", "No reservation matches this reference and phone number."));
	}

	private boolean owns(Reservation r, ReservationAccess access) {
		if (access.userId() != null && r.customerId() != null) {
			var mine = customers.findByAuthUserId(access.userId());
			if (mine.isPresent() && mine.get().id().equals(r.customerId())) {
				return true;
			}
		}
		return access.phone() != null && r.phoneMatches(access.phone());
	}
}
