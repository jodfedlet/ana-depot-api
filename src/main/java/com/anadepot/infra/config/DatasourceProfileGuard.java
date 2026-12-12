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
		if (!local(url) && !hosted) {
			throw new IllegalStateException("Refusing to start: the database is not local and SPRING_PROFILES_ACTIVE is neither dev nor prod");
		}
	}

	private static final java.util.Set<String> LOOPBACK = java.util.Set.of("localhost", "127.0.0.1", "::1", "[::1]");

	/**
	 * Local = every host of the JDBC URL is a loopback name (SEC-009: before, "localhost" ANYWHERE in the URL counted, so {@code //localhost.db.example/} or a
	 * {@code ?x=localhost} parameter passed as local and a shared database could run with the local defaults).
	 */
	static boolean local(String url) {
		if (url == null || url.isBlank() || url.startsWith("jdbc:h2:")) {
			return true;
		}
		int start = url.indexOf("//");
		if (start < 0) {
			return false;
		}
		var rest = url.substring(start + 2);
		int end = rest.length();
		for (char c : new char[] { '/', '?', '#' }) {
			int i = rest.indexOf(c);
			if (i >= 0 && i < end) {
				end = i;
			}
		}
		var authority = rest.substring(0, end);
		authority = authority.substring(authority.lastIndexOf('@') + 1);
		if (authority.isEmpty()) {
			return false;
		}
		for (var hostPort : authority.split(",")) {
			var host = hostPort.startsWith("[") ? hostPort.substring(0, hostPort.indexOf(']') + 1) : hostPort.replaceFirst(":\\d*$", "");
			if (!LOOPBACK.contains(host.toLowerCase(java.util.Locale.ROOT))) {
				return false;
			}
		}
		return true;
	}
}
