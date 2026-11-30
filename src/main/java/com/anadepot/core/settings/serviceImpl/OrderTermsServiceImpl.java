package com.anadepot.core.settings.serviceImpl;

import com.anadepot.core.settings.model.OrderTerms;
import com.anadepot.core.settings.repository.OrderTermsRepository;
import com.anadepot.core.settings.service.OrderTermsService;
import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.DomainEvent;
import com.anadepot.core.shared.DomainEventRecorder;
import com.anadepot.core.shared.TransactionBoundary;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;

public class OrderTermsServiceImpl implements OrderTermsService {

	private static final UUID AGGREGATE = UUID.nameUUIDFromBytes("store_settings:terms".getBytes(java.nio.charset.StandardCharsets.UTF_8));

	private final OrderTermsRepository repository;
	private final String configuredVersion;
	private final AuditRecorder audit;
	private final DomainEventRecorder events;
	private final TransactionBoundary tx;
	private final Clock clock;

	public OrderTermsServiceImpl(OrderTermsRepository repository, String configuredVersion, AuditRecorder audit, DomainEventRecorder events, TransactionBoundary tx, Clock clock) {
		this.repository = repository;
		this.configuredVersion = configuredVersion == null || configuredVersion.isBlank() ? null : configuredVersion.strip();
		this.audit = audit;
		this.events = events;
		this.tx = tx;
		this.clock = clock;
	}

	@Override
	public OrderTerms current() {
		return tx.inTransaction(() -> repository.find().orElseGet(this::fallback));
	}

	private OrderTerms fallback() {
		return configuredVersion == null ? OrderTerms.none() : new OrderTerms(configuredVersion, null, null, null, null, OrderTerms.Source.CONFIGURATION);
	}

	@Override
	public OrderTerms publish(String version, String url, Long expectedVersion, Actor actor) {
		var candidate = OrderTerms.validated(version, url);
		return tx.inTransaction(() -> {
			var before = current();
			var saved = repository.save(candidate, expectedVersion, clock.instant(), actor == null ? null : actor.userId());
			audit.record(AuditEvent.of("ORDER_TERMS_PUBLISHED", "store_settings", "terms", actor == null ? Actor.system() : actor,
					before.published() ? Map.of("version", before.version()) : Map.of(), Map.of("version", saved.version(), "hasLink", saved.url() != null), null));
			events.record(new DomainEvent("settings.terms_published", "store_settings", AGGREGATE, saved.storedVersion() == null ? 0 : saved.storedVersion(), Map.of("version", saved.version())));
			return saved;
		});
	}

	@Override
	public OrderTerms unpublish(Long expectedVersion, Actor actor) {
		return tx.inTransaction(() -> {
			var before = current();
			repository.delete(expectedVersion);
			audit.record(AuditEvent.of("ORDER_TERMS_UNPUBLISHED", "store_settings", "terms", actor == null ? Actor.system() : actor,
					before.published() ? Map.of("version", before.version()) : Map.of(), Map.of(), null));
			events.record(new DomainEvent("settings.terms_unpublished", "store_settings", AGGREGATE, expectedVersion == null ? 0 : expectedVersion + 1, Map.of()));
			return current();
		});
	}
}
