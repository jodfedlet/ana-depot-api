package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.ManualPayment;
import com.anadepot.core.payment.model.ManualPaymentEvent;
import com.anadepot.core.payment.model.ManualPaymentQuery;
import com.anadepot.core.payment.model.ManualPaymentReceipt;
import com.anadepot.core.payment.model.ManualPaymentStatus;
import com.anadepot.core.payment.repository.ManualPaymentRepository;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.ActorKind;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.PageResult;
import com.anadepot.core.shared.money.Money;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
class ManualPaymentRepositoryAdapter implements ManualPaymentRepository {

	private final ManualPaymentJpaRepository payments;
	private final ManualPaymentReceiptJpaRepository receipts;
	private final ManualPaymentEventJpaRepository events;
	@PersistenceContext
	private EntityManager em;

	ManualPaymentRepositoryAdapter(ManualPaymentJpaRepository payments, ManualPaymentReceiptJpaRepository receipts, ManualPaymentEventJpaRepository events) {
		this.payments = payments;
		this.receipts = receipts;
		this.events = events;
	}

	@Override
	public ManualPayment insert(ManualPayment p) {
		var e = new ManualPaymentEntity();
		e.id = p.id();
		e.reservationId = p.reservationId();
		e.method = p.method();
		e.currency = p.expected().currency();
		e.expectedAmount = p.expected().amount();
		e.recipientPhone = p.recipientPhone();
		e.createdAt = p.createdAt();
		copy(p, e);
		return toDomain(payments.saveAndFlush(e));
	}

	@Override
	public ManualPayment update(ManualPayment p) {
		var e = payments.findById(p.id()).orElseThrow();
		if (e.version != p.version()) {
			throw new DomainRuleViolation("concurrent_update", "The payment was changed by someone else. Reload and try again.");
		}
		copy(p, e);
		return toDomain(payments.saveAndFlush(e));
	}

	private static void copy(ManualPayment p, ManualPaymentEntity e) {
		e.status = p.status();
		e.resubmissionAllowed = p.resubmissionAllowed();
		e.receiptCount = p.receiptCount();
		e.currentReceiptId = p.currentReceiptId();
		e.reason = p.reason();
		e.reviewStartedBy = p.reviewStartedBy();
		e.reviewStartedAt = p.reviewStartedAt();
		e.decidedBy = p.decidedBy();
		e.decidedAt = p.decidedAt();
		e.verifiedAmount = p.verified() == null ? null : p.verified().amount();
		e.verifiedCurrency = p.verified() == null ? null : p.verified().currency();
		e.ledgerPaymentId = p.ledgerPaymentId();
		e.requiresAttention = p.requiresAttention();
		e.attentionReason = p.attentionReason();
		e.updatedAt = p.updatedAt();
	}

	@Override
	public Optional<ManualPayment> find(UUID id) {
		return payments.findById(id).map(ManualPaymentRepositoryAdapter::toDomain);
	}

	@Override
	public Optional<ManualPayment> findForUpdate(UUID id) {
		return payments.lockById(id).map(ManualPaymentRepositoryAdapter::toDomain);
	}

	@Override
	public Optional<ManualPayment> findByReservation(UUID reservationId) {
		var all = payments.findByReservationIdOrderByCreatedAtDesc(reservationId);
		return all.stream().filter(e -> e.status != ManualPaymentStatus.CANCELLED).findFirst().or(() -> all.stream().findFirst()).map(ManualPaymentRepositoryAdapter::toDomain);
	}

	@Override
	public PageResult<ManualPayment> page(ManualPaymentQuery q, PageRequest page) {
		var from = new StringBuilder(" from ManualPaymentEntity m where 1 = 1");
		var params = new LinkedHashMap<String, Object>();
		if (!q.statuses().isEmpty()) {
			from.append(" and m.status in :statuses");
			params.put("statuses", q.statuses());
		}
		if (q.method() != null) {
			from.append(" and m.method = :method");
			params.put("method", q.method());
		}
		if (q.reservationId() != null) {
			from.append(" and m.reservationId = :reservation");
			params.put("reservation", q.reservationId());
		}
		if (q.requiresAttention() != null) {
			from.append(" and m.requiresAttention = :attention");
			params.put("attention", q.requiresAttention());
		}
		if (q.search() != null && !q.search().isBlank()) {
			from.append(" and exists (select r.id from ReservationEntity r where r.id = m.reservationId and upper(r.reference) like :search)");
			params.put("search", "%" + q.search().strip().toUpperCase(java.util.Locale.ROOT).replace("%", "").replace("_", "") + "%");
		}
		// oldest waiting first: the queue is worked from the top
		var query = em.createQuery("select m" + from + " order by m.updatedAt asc, m.id", ManualPaymentEntity.class);
		var count = em.createQuery("select count(m)" + from, Long.class);
		params.forEach((k, v) -> {
			query.setParameter(k, v);
			count.setParameter(k, v);
		});
		query.setFirstResult(page.page() * page.size()).setMaxResults(page.size());
		return new PageResult<>(query.getResultList().stream().map(ManualPaymentRepositoryAdapter::toDomain).toList(), page.page(), page.size(), count.getSingleResult());
	}

	@Override
	public ManualPaymentReceipt insertReceipt(ManualPaymentReceipt r) {
		var e = new ManualPaymentReceiptEntity();
		e.id = r.id();
		e.manualPaymentId = r.manualPaymentId();
		e.sequence = r.sequence();
		e.storageKey = r.storageKey();
		e.contentType = r.contentType();
		e.sizeBytes = r.sizeBytes();
		e.sha256 = r.sha256();
		e.submittedAt = r.submittedAt();
		e.submittedByKind = r.submittedBy().kind().name();
		e.submittedByUserId = r.submittedBy().userId();
		receipts.saveAndFlush(e);
		return r;
	}

	@Override
	public Optional<ManualPaymentReceipt> findReceipt(UUID id) {
		return receipts.findById(id).map(ManualPaymentRepositoryAdapter::toDomain);
	}

	@Override
	public List<ManualPaymentReceipt> receipts(UUID manualPaymentId) {
		return receipts.findByManualPaymentIdOrderBySequenceAsc(manualPaymentId).stream().map(ManualPaymentRepositoryAdapter::toDomain).toList();
	}

	@Override
	public boolean receiptHashExists(UUID manualPaymentId, String sha256) {
		return receipts.existsByManualPaymentIdAndSha256(manualPaymentId, sha256);
	}

	@Override
	public int otherPaymentsWithSameFile(UUID manualPaymentId, String sha256) {
		return (int) receipts.countBySha256AndManualPaymentIdNot(sha256, manualPaymentId);
	}

	@Override
	public ManualPaymentEvent insertEvent(ManualPaymentEvent ev) {
		var e = new ManualPaymentEventEntity();
		e.id = ev.id();
		e.manualPaymentId = ev.manualPaymentId();
		e.type = ev.type();
		e.fromStatus = ev.from();
		e.toStatus = ev.to();
		e.actorKind = ev.actor().kind().name();
		e.actorUserId = ev.actor().userId();
		e.reason = ev.reason();
		e.receiptId = ev.receiptId();
		e.amount = ev.amount() == null ? null : ev.amount().amount();
		e.currency = ev.amount() == null ? null : ev.amount().currency();
		e.createdAt = ev.at();
		events.saveAndFlush(e);
		return ev;
	}

	@Override
	public Optional<ManualPaymentEvent> findEvent(UUID id) {
		return events.findById(id).map(ManualPaymentRepositoryAdapter::toDomain);
	}

	@Override
	public List<ManualPaymentEvent> events(UUID manualPaymentId) {
		return events.findByManualPaymentIdOrderByCreatedAtAscIdAsc(manualPaymentId).stream().map(ManualPaymentRepositoryAdapter::toDomain).toList();
	}

	@Override
	public long countAwaitingDecision() {
		return payments.countAwaitingDecision();
	}

	private static ManualPayment toDomain(ManualPaymentEntity e) {
		return new ManualPayment(e.id, e.reservationId, e.method, new Money(e.expectedAmount, e.currency), e.recipientPhone, e.status, e.resubmissionAllowed, e.receiptCount, e.currentReceiptId,
				e.reason, e.reviewStartedBy, e.reviewStartedAt, e.decidedBy, e.decidedAt, e.verifiedAmount == null ? null : new Money(e.verifiedAmount, e.verifiedCurrency), e.ledgerPaymentId,
				e.requiresAttention, e.attentionReason, e.version, e.createdAt, e.updatedAt);
	}

	private static ManualPaymentReceipt toDomain(ManualPaymentReceiptEntity e) {
		return new ManualPaymentReceipt(e.id, e.manualPaymentId, e.sequence, e.storageKey, e.contentType, e.sizeBytes, e.sha256, e.submittedAt, new Actor(ActorKind.valueOf(e.submittedByKind), e.submittedByUserId));
	}

	private static ManualPaymentEvent toDomain(ManualPaymentEventEntity e) {
		var amount = e.amount == null ? null : new Money(e.amount, e.currency);
		return new ManualPaymentEvent(e.id, e.manualPaymentId, e.type, e.fromStatus, e.toStatus, new Actor(ActorKind.valueOf(e.actorKind), e.actorUserId), e.reason, e.receiptId, amount, e.createdAt);
	}
}
