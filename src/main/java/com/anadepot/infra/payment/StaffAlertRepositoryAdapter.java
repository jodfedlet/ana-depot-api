package com.anadepot.infra.payment;

import com.anadepot.core.payment.model.StaffAlert;
import com.anadepot.core.payment.repository.StaffAlertRepository;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.PageResult;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@Transactional
class StaffAlertRepositoryAdapter implements StaffAlertRepository {

	private final StaffAlertJpaRepository alerts;
	@PersistenceContext
	private EntityManager em;

	StaffAlertRepositoryAdapter(StaffAlertJpaRepository alerts) {
		this.alerts = alerts;
	}

	@Override
	public boolean insertIfAbsent(StaffAlert a) {
		if (alerts.existsByDedupeKey(a.dedupeKey())) {
			return false;
		}
		var e = new StaffAlertEntity();
		e.id = a.id();
		e.dedupeKey = a.dedupeKey();
		e.type = a.type();
		e.audience = a.audience();
		e.reservationId = a.reservationId();
		e.manualPaymentId = a.manualPaymentId();
		e.reference = a.reference();
		e.createdAt = a.createdAt();
		alerts.saveAndFlush(e);
		return true;
	}

	@Override
	public PageResult<StaffAlert> page(Collection<StaffAlert.Audience> audiences, boolean onlyOpen, PageRequest page) {
		var where = " from StaffAlertEntity a where a.audience in :audiences" + (onlyOpen ? " and a.acknowledgedAt is null" : "");
		var query = em.createQuery("select a" + where + " order by a.createdAt desc, a.id", StaffAlertEntity.class).setParameter("audiences", audiences);
		var count = em.createQuery("select count(a)" + where, Long.class).setParameter("audiences", audiences);
		query.setFirstResult(page.page() * page.size()).setMaxResults(page.size());
		return new PageResult<>(query.getResultList().stream().map(StaffAlertRepositoryAdapter::toDomain).toList(), page.page(), page.size(), count.getSingleResult());
	}

	@Override
	public long countOpen(Collection<StaffAlert.Audience> audiences) {
		return em.createQuery("select count(a) from StaffAlertEntity a where a.audience in :audiences and a.acknowledgedAt is null", Long.class).setParameter("audiences", audiences).getSingleResult();
	}

	@Override
	public Optional<StaffAlert> find(UUID id) {
		return alerts.findById(id).map(StaffAlertRepositoryAdapter::toDomain);
	}

	@Override
	public void acknowledge(UUID id, UUID by, Instant at) {
		em.createQuery("update StaffAlertEntity a set a.acknowledgedAt = :at, a.acknowledgedBy = :by where a.id = :id and a.acknowledgedAt is null").setParameter("at", at).setParameter("by", by)
				.setParameter("id", id).executeUpdate();
	}

	@Override
	public int acknowledgeAll(Collection<StaffAlert.Audience> audiences, UUID by, Instant at) {
		return em.createQuery("update StaffAlertEntity a set a.acknowledgedAt = :at, a.acknowledgedBy = :by where a.audience in :audiences and a.acknowledgedAt is null")
				.setParameter("at", at).setParameter("by", by).setParameter("audiences", audiences).executeUpdate();
	}

	private static StaffAlert toDomain(StaffAlertEntity e) {
		return new StaffAlert(e.id, e.dedupeKey, e.type, e.audience, e.reservationId, e.manualPaymentId, e.reference, e.createdAt, e.acknowledgedAt, e.acknowledgedBy);
	}
}
