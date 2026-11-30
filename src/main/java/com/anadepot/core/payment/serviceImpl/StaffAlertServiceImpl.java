package com.anadepot.core.payment.serviceImpl;

import com.anadepot.core.payment.model.StaffAlert;
import com.anadepot.core.payment.repository.StaffAlertRepository;
import com.anadepot.core.payment.service.StaffAlertService;
import com.anadepot.core.shared.NotFoundException;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.PageResult;
import com.anadepot.core.shared.TransactionBoundary;
import java.time.Clock;
import java.util.Collection;
import java.util.UUID;

public class StaffAlertServiceImpl implements StaffAlertService {

	private final StaffAlertRepository alerts;
	private final TransactionBoundary tx;
	private final Clock clock;

	public StaffAlertServiceImpl(StaffAlertRepository alerts, TransactionBoundary tx, Clock clock) {
		this.alerts = alerts;
		this.tx = tx;
		this.clock = clock;
	}

	@Override
	public PageResult<StaffAlert> list(Collection<StaffAlert.Audience> audiences, boolean onlyOpen, PageRequest page) {
		return audiences.isEmpty() ? new PageResult<>(java.util.List.of(), page.page(), page.size(), 0) : alerts.page(audiences, onlyOpen, page);
	}

	@Override
	public long countOpen(Collection<StaffAlert.Audience> audiences) {
		return audiences.isEmpty() ? 0 : alerts.countOpen(audiences);
	}

	@Override
	public void acknowledge(UUID id, Collection<StaffAlert.Audience> audiences, UUID by) {
		tx.inTransaction(() -> {
			var alert = alerts.find(id).filter(a -> audiences.contains(a.audience())).orElseThrow(() -> new NotFoundException("Alert", id));
			alerts.acknowledge(alert.id(), by, clock.instant());
		});
	}

	@Override
	public int acknowledgeAll(Collection<StaffAlert.Audience> audiences, UUID by) {
		return audiences.isEmpty() ? 0 : tx.inTransaction(() -> alerts.acknowledgeAll(audiences, by, clock.instant()));
	}
}
