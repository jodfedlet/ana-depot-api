package com.anadepot.core.payment.service;

import com.anadepot.core.payment.model.StaffAlert;
import com.anadepot.core.shared.PageRequest;
import com.anadepot.core.shared.PageResult;
import java.util.Collection;
import java.util.UUID;

/** The team's in-app notifications. The caller passes the audiences its permissions allow; an alert of another audience is never returned or acknowledged. */
public interface StaffAlertService {

	PageResult<StaffAlert> list(Collection<StaffAlert.Audience> audiences, boolean onlyOpen, PageRequest page);

	long countOpen(Collection<StaffAlert.Audience> audiences);

	void acknowledge(UUID id, Collection<StaffAlert.Audience> audiences, UUID by);

	int acknowledgeAll(Collection<StaffAlert.Audience> audiences, UUID by);
}
