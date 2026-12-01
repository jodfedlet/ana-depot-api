package com.anadepot.infra.config;

import jakarta.annotation.PostConstruct;
import java.util.Arrays;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * A database that is not on this machine is a shared database. Starting without the {@code dev} or {@code prod} profile would keep the
 * local defaults (staff MFA off, mail only logged, HSTS off). Local and test databases are recognised by their host.
 */
@Component
class DatasourceProfileGuard {

	private final Environment environment;

	DatasourceProfileGuard(Environment environment) {
		this.environment = environment;
	}

	@PostConstruct
	void check() {
		var url = environment.getProperty("spring.datasource.url", "");
		var profiles = Arrays.asList(environment.getActiveProfiles());
		boolean hosted = profiles.contains("dev") || profiles.contains("prod");
		if (hosted && url.isBlank()) {
			throw new IllegalStateException("Refusing to start: SPRING_DATASOURCE_URL is not set");
		}
		boolean local = url.isBlank() || url.contains("localhost") || url.contains("127.0.0.1") || url.startsWith("jdbc:h2:");
		if (!local && !hosted) {
			throw new IllegalStateException("Refusing to start: the database is not local and SPRING_PROFILES_ACTIVE is neither dev nor prod");
		}
	}
}
