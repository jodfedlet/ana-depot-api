package com.anadepot.infra.config;

import ch.qos.logback.classic.LoggerContext;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.tracing.exporter.SpanExportingPredicate;
import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.instrumentation.logback.appender.v1_0.OpenTelemetryAppender;
import io.sentry.SentryOptions.BeforeSendCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

/** What leaves for New Relic and Sentry besides the metrics, and what never does (ADR 0010). */
@Configuration
class MonitoringConfig {

	private static final Logger log = LoggerFactory.getLogger(MonitoringConfig.class);

	/** The log lines, with the correlation id and the trace they belong to. */
	@Bean
	@ConditionalOnProperty("management.logging.export.otlp.enabled")
	DisposableBean logsToNewRelic(OpenTelemetry openTelemetry) {
		var context = (LoggerContext) LoggerFactory.getILoggerFactory();
		var root = context.getLogger(Logger.ROOT_LOGGER_NAME);
		var appender = new OpenTelemetryAppender();
		appender.setContext(context);
		appender.setCaptureMdcAttributes("correlationId"); // one by one: what is added to the MDC later does not leave by itself
		appender.setOpenTelemetry(openTelemetry);
		appender.start();
		root.addAppender(appender);
		return () -> root.detachAppender(appender);
	}

	/** Addresses never leave: they hold references. The template ({@code uri}) says which operation it was. */
	@Bean
	ObservationFilter withoutAddresses() {
		return context -> {
			context.removeHighCardinalityKeyValue("http.url");
			return context;
		};
	}

	@Bean
	SpanExportingPredicate noHealthChecks() {
		return span -> !span.getTags().getOrDefault("uri", "").startsWith("/actuator");
	}

	/** Exceptions only: an error line without one, such as the line of a request that failed, is the same failure again or an alert's business. */
	@Bean
	BeforeSendCallback exceptionsOnly() {
		return (event, hint) -> {
			if (event.getThrowable() == null) return null;
			event.setRequest(null);
			event.setUser(null);
			// The logging context whole, whatever is in it: only the correlation id is ours to send.
			event.getContexts().remove("MDC");
			var correlationId = MDC.get("correlationId");
			if (correlationId != null) event.setTag("correlationId", correlationId);
			return event;
		};
	}

	/** The API works without monitoring, but nobody may think it is watched when it is not. */
	@Bean
	@Profile({"dev", "prod"})
	DisposableBean missingMonitoring(@Value("${ana.monitoring.new-relic-license-key}") String newRelic, @Value("${sentry.dsn}") String sentry) {
		if (newRelic.isBlank()) log.warn("New Relic gets nothing: NEW_RELIC_LICENSE_KEY is not set");
		if (sentry.isBlank()) log.warn("Sentry gets no errors: SENTRY_DSN is not set");
		return () -> { };
	}
}
