package com.anadepot.core.settings.service;

import com.anadepot.core.settings.model.OrderTerms;
import com.anadepot.core.shared.Actor;

/** The order conditions the store publishes. The effective terms are what the owner published, else the deployment default, else none. */
public interface OrderTermsService {

	/** Never null: {@link OrderTerms#none()} when nothing is published anywhere. */
	OrderTerms current();

	OrderTerms publish(String version, String url, Long expectedVersion, Actor actor);

	/** Customers are no longer asked to accept anything (a deployment default, when configured, applies again). */
	OrderTerms unpublish(Long expectedVersion, Actor actor);
}
