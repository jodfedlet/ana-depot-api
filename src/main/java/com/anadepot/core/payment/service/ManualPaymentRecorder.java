package com.anadepot.core.payment.service;

import com.anadepot.core.notification.model.NotificationRequest;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.notification.service.NotificationRecorder;
import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentEventType;
import com.anadepot.core.payment.model.ManualPaymentStatus;
import com.anadepot.core.payment.model.StaffAlert;
import com.anadepot.core.payment.model.StaffAlertType;
import com.anadepot.core.payment.repository.ManualPaymentRepository;
import com.anadepot.core.payment.repository.StaffAlertRepository;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.DomainEvent;
import com.anadepot.core.shared.DomainEventRecorder;
import com.anadepot.core.shared.OperationMetrics;
import com.anadepot.core.shared.money.Money;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Everything that must happen IN THE TRANSACTION of a manual payment change, in one place: the history line, the customer message (queued for the dispatcher, never sent here), the team
 * alert, the outbox event, the audit entry and the metric. A caller that has changed a payment calls {@link #record} once, so no step can be forgotten or done twice.
 */
public final class ManualPaymentRecorder {

	private final ManualPaymentRepository repository;
	private final NotificationRecorder notifications;
	private final StaffAlertRepository alerts;
	private final AuditRecorder audit;
	private final DomainEventRecorder events;
	private final OperationMetrics metrics;
	private final Clock clock;

	public ManualPaymentRecorder(ManualPaymentRepository repository, NotificationRecorder notifications, StaffAlertRepository alerts, AuditRecorder audit, DomainEventRecorder events,
			OperationMetrics metrics, Clock clock) {
		this.repository = repository;
		this.notifications = notifications;
		this.alerts = alerts;
		this.audit = audit;
		this.events = events;
		this.metrics = metrics;
		this.clock = clock;
	}

	/** What a change produces. {@code customerMessage} / {@code alert} may be null (nothing to tell that audience). */
	public record Change(ManualPaymentEventType type, ManualPaymentStatus from, ManualPayment payment, Reservation reservation, Actor actor, String reason, UUID receiptId, Money amount,
			NotificationType customerMessage, StaffAlertType alert, String alertKey) {
	}

	public ManualPaymentEvent record(Change c) {
		var now = clock.instant();
		var p = c.payment();
		var event = repository.insertEvent(new ManualPaymentEvent(UUID.randomUUID(), p.id(), c.type(), c.from(), p.status(), c.actor() == null ? Actor.system() : c.actor(), c.reason(), c.receiptId(),
				c.amount(), now));
		if (c.customerMessage() != null) {
			// queued in THIS transaction (commits or rolls back with the change), sent later by the dispatcher with retry and deduplication
			notifications.record(NotificationRequest.manualPayment(c.customerMessage(), c.reservation().id(), event.id(), c.reservation().locale(), c.reservation().contact().email()));
		}
		if (c.alert() != null) {
			alerts.insertIfAbsent(StaffAlert.of(c.alert(), c.alert().name() + ":" + (c.alertKey() == null ? event.id() : c.alertKey()), c.reservation().id(), p.id(), c.reservation().reference(), now));
		}
		var payload = new LinkedHashMap<String, Object>();
		payload.put("reservationReference", c.reservation().reference());
		payload.put("manualPaymentId", p.id().toString());
		payload.put("method", p.method().name());
		payload.put("status", p.status().name());
		payload.put("currency", p.expected().currency().name());
		payload.put("amount", p.expected().amount().toPlainString());
		events.record(new DomainEvent("manual_payment." + c.type().name().toLowerCase(java.util.Locale.ROOT), "manual_payment", p.id(), p.version() + 1, payload));
		// no personal text and no reason body in the audit trail: the reason lives in the history table, here only that one was given
		Map<String, Object> previous = c.from() == null ? Map.of() : Map.of("status", c.from().name());
		var current = new LinkedHashMap<String, Object>();
		current.put("status", p.status().name());
		current.put("method", p.method().name());
		current.put("amount", p.expected().toString());
		if (c.reason() != null) {
			current.put("reasonLength", c.reason().length());
		}
		audit.record(AuditEvent.of("MANUAL_PAYMENT_" + c.type().name(), "reservation", c.reservation().id(), c.actor() == null ? Actor.system() : c.actor(), previous, current, null));
		metrics.count("manual_payment." + c.type().name().toLowerCase(java.util.Locale.ROOT), "method", p.method().name());
		return event;
	}

	/** A team alert without a payment change (a new reservation, a customer cancellation). Deduplicated by key. */
	public void alert(StaffAlertType type, String key, Reservation r, UUID manualPaymentId) {
		alerts.insertIfAbsent(StaffAlert.of(type, type.name() + ":" + key, r.id(), manualPaymentId, r.reference(), clock.instant()));
	}
}
