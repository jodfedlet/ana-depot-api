package com.anadepot.infra.config;

import java.util.ArrayList;
import java.util.Arrays;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;

/**
 * Runs before any bean exists, so before the datasource or Flyway can touch a database: the database URL, user and password are required (and, in dev
 * and prod, a way to verify tokens: SUPABASE_JWT_ISSUER or SUPABASE_URL), and a missing one stops the start-up naming the variable (never a value).
 * The test profile supplies its own datasource later.
 */
public class RequiredDatasourceConfig implements EnvironmentPostProcessor, Ordered {

	@Override
	public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
		var profiles = Arrays.asList(environment.getActiveProfiles());
		if (profiles.contains("test")) {
			return;
		}
		var missing = new ArrayList<String>();
		for (var name : new String[] {"url", "username", "password"}) {
			var value = environment.getProperty("spring.datasource." + name);
			if (blank(value)) {
				missing.add("SPRING_DATASOURCE_" + name.toUpperCase());
			}
		}
		if ((profiles.contains("dev") || profiles.contains("prod")) && blank(environment.getProperty("ana.security.jwt-issuer"))
				&& blank(environment.getProperty("ana.security.supabase-url"))) {
			missing.add("SUPABASE_JWT_ISSUER or SUPABASE_URL");
		}
		if (!missing.isEmpty()) {
			throw new IllegalStateException("Required configuration is missing: " + String.join(", ", missing));
		}
	}

	private static boolean blank(String value) {
		return value == null || value.isBlank();
	}

	@Override
	public int getOrder() {
		return Ordered.LOWEST_PRECEDENCE; // after the application*.yaml files are loaded
	}
}
