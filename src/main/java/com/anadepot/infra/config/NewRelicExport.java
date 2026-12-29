package com.anadepot.infra.config;

import java.util.Map;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** Switches the export of metrics, traces and logs on when there is a New Relic key, so the key is the only setting. */
public class NewRelicExport implements EnvironmentPostProcessor {

	@Override
	public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
		if (environment.getProperty("ana.monitoring.new-relic-license-key", "").isBlank()) return;
		environment.getPropertySources().addFirst(new MapPropertySource("newRelicExport", Map.of(
				"management.otlp.metrics.export.enabled", true,
				"management.tracing.export.otlp.enabled", true,
				"management.logging.export.otlp.enabled", true)));
	}
}
