package com.anadepot.infra.settings;

import com.anadepot.core.settings.model.OrderTerms;
import com.anadepot.core.settings.repository.OrderTermsRepository;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.infra.persistence.Json;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** The published order conditions live in the generic {@code store_settings} table under the key {@code terms}. */
@Component
@Transactional
class OrderTermsRepositoryAdapter implements OrderTermsRepository {

	private static final String KEY = "terms";

	private final StoreSettingJpaRepository jpa;

	OrderTermsRepositoryAdapter(StoreSettingJpaRepository jpa) {
		this.jpa = jpa;
	}

	@Override
	public Optional<OrderTerms> find() {
		return jpa.findById(KEY).map(OrderTermsRepositoryAdapter::toDomain);
	}

	@Override
	public OrderTerms save(OrderTerms terms, Long expectedVersion, Instant at, UUID by) {
		var entity = jpa.findById(KEY).orElse(null);
		if (entity == null) {
			if (expectedVersion != null) {
				throw conflict();
			}
			entity = new StoreSettingEntity();
			entity.settingKey = KEY;
		} else if (!Objects.equals(entity.version, expectedVersion)) {
			throw conflict();
		}
		var value = new LinkedHashMap<String, Object>();
		value.put("version", terms.version());
		value.put("url", terms.url());
		entity.value = Json.write(value);
		entity.updatedAt = at;
		entity.updatedBy = by;
		return toDomain(jpa.saveAndFlush(entity));
	}

	@Override
	public void delete(Long expectedVersion) {
		var entity = jpa.findById(KEY).orElse(null);
		if (entity == null) {
			if (expectedVersion != null) {
				throw conflict();
			}
			return;
		}
		if (!Objects.equals(entity.version, expectedVersion)) {
			throw conflict();
		}
		jpa.delete(entity);
		jpa.flush();
	}

	private static DomainRuleViolation conflict() {
		return new DomainRuleViolation("concurrent_update", "The order conditions were changed by someone else. Reload and try again.");
	}

	private static OrderTerms toDomain(StoreSettingEntity e) {
		var map = Json.readMap(e.value);
		var url = map.get("url");
		return new OrderTerms(String.valueOf(map.get("version")), url == null ? null : String.valueOf(url), e.version, e.updatedAt, e.updatedBy, OrderTerms.Source.STORE);
	}
}
