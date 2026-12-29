package com.anadepot.infra.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.CompositeMeterRegistryAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.export.otlp.OtlpMetricsExportAutoConfiguration;
import org.springframework.boot.micrometer.observation.autoconfigure.ObservationAutoConfiguration;
import org.springframework.boot.micrometer.tracing.autoconfigure.MicrometerTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.OpenTelemetryTracingAutoConfiguration;
import org.springframework.boot.micrometer.tracing.opentelemetry.autoconfigure.otlp.OtlpTracingAutoConfiguration;
import org.springframework.boot.opentelemetry.autoconfigure.OpenTelemetrySdkAutoConfiguration;
import org.springframework.boot.opentelemetry.autoconfigure.logging.OpenTelemetryLoggingAutoConfiguration;
import org.springframework.boot.opentelemetry.autoconfigure.logging.otlp.OtlpLoggingAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

/** The API's own settings, with stand-ins for New Relic and Sentry: what arrives there, and what must not. No account is involved. */
class MonitoringExportTest {

	private static final String KEY = "license-key-for-tests";

	@Configuration
	@ComponentScan(basePackages = "com.anadepot.infra.config", useDefaultFilters = false,
			includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = ".*\\.MonitoringConfig"))
	@ImportAutoConfiguration({MetricsAutoConfiguration.class, CompositeMeterRegistryAutoConfiguration.class, OtlpMetricsExportAutoConfiguration.class,
			ObservationAutoConfiguration.class, MicrometerTracingAutoConfiguration.class, OpenTelemetrySdkAutoConfiguration.class,
			OpenTelemetryTracingAutoConfiguration.class, OtlpTracingAutoConfiguration.class, OpenTelemetryLoggingAutoConfiguration.class,
			OtlpLoggingAutoConfiguration.class, io.sentry.spring.boot4.SentryAutoConfiguration.class, io.sentry.spring.boot4.SentryLogbackAppenderAutoConfiguration.class})
	static class OnlyMonitoring {}

	private final Map<String, String> received = new ConcurrentHashMap<>();
	private HttpServer server;

	@BeforeEach
	void standIns() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			var body = exchange.getRequestBody().readAllBytes();
			if ("gzip".equals(exchange.getRequestHeaders().getFirst("Content-Encoding"))) {
				try (var input = new GZIPInputStream(new ByteArrayInputStream(body))) {
					body = input.readAllBytes();
				}
			}
			var path = exchange.getRequestURI().getPath();
			var text = switch (path) {
				case "/v1/metrics" -> ExportMetricsServiceRequest.parseFrom(body).toString();
				case "/v1/traces" -> ExportTraceServiceRequest.parseFrom(body).toString();
				case "/v1/logs" -> ExportLogsServiceRequest.parseFrom(body).toString();
				default -> new String(body);
			};
			var allowed = !path.startsWith("/v1/") || KEY.equals(exchange.getRequestHeaders().getFirst("api-key"));
			received.merge(allowed ? path : "refused", text, String::concat);
			exchange.sendResponseHeaders(200, 2);
			exchange.getResponseBody().write("{}".getBytes());
			exchange.close();
		});
		server.start();
	}

	@AfterEach
	void stop() {
		server.stop(0);
		MDC.clear();
	}

	@Test
	void theKeysAloneSendEverythingWithoutWhatIsPrivate() throws InterruptedException {
		try (var context = start("prod", "--NEW_RELIC_LICENSE_KEY=" + KEY, "--SENTRY_DSN=http://key@127.0.0.1:" + server.getAddress().getPort() + "/1", "--management.otlp.metrics.export.step=1s",
				"--management.tracing.sampling.probability=1")) {
			context.getBean(MeterRegistry.class).counter("anadepot.operations", "operation", "payment.test").increment();
			MDC.put("correlationId", "corr-1");
			MDC.put("phone", "+50937000000");
			var log = LoggerFactory.getLogger("com.anadepot.test");
			Observation.createNotStarted("order", context.getBean(ObservationRegistry.class))
					.highCardinalityKeyValue("http.url", "/reservations/ANA-SECRET")
					.observe(() -> log.info("a line of the request"));
			log.error("the line of a request that failed");
			log.error("Unexpected error", new IllegalStateException("broken"));
			for (int i = 0; i < 200 && !(received.getOrDefault("/v1/metrics", "").contains("anadepot.operations")
					&& received.keySet().containsAll(List.of("/v1/traces", "/v1/logs", "/api/1/envelope/"))); i++) Thread.sleep(100);
		}

		assertThat(received).containsKeys("/v1/metrics", "/v1/traces", "/v1/logs", "/api/1/envelope/").doesNotContainKey("refused");
		assertThat(received.get("/v1/metrics")).contains("anadepot.operations");
		assertThat(received.get("/v1/traces")).contains("\"order\"");
		assertThat(received.get("/v1/logs")).contains("a line of the request", "corr-1").containsPattern("trace_id: \"");
		for (var signal : List.of("/v1/metrics", "/v1/traces", "/v1/logs")) {
			assertThat(received.get(signal)).contains("ana-depot-api", "abc123")
					.containsPattern("key: \"deployment.environment\"\\s+value \\{\\s+string_value: \"production\"");
		}
		assertThat(received.get("/api/1/envelope/")).contains("IllegalStateException", "\"environment\":\"production\"", "\"release\":\"abc123\"", "\"correlationId\":\"corr-1\"")
				.doesNotContain("\"message\":{\"formatted\":\"the line of a request that failed\"");
		assertThat(received.values()).allSatisfy(sent -> assertThat(sent).doesNotContain("ANA-SECRET", "+50937000000", KEY));
	}

	@Test
	void withoutKeysNothingLeavesAndOnlyTheProdProfileIsProduction() {
		for (var expected : Map.of("prod", "production/production", "dev", "development/development-server", "local", "development/local").entrySet()) {
			try (var context = start(expected.getKey())) {
				LoggerFactory.getLogger("com.anadepot.test").error("nobody hears it", new IllegalStateException());
				var environment = context.getEnvironment();
				assertThat(environment.getProperty("ana.monitoring.environment") + "/" + environment.getProperty("ana.monitoring.deployment"))
						.isEqualTo(expected.getValue());
				assertThat(environment.getProperty("management.otlp.metrics.export.enabled")).isEqualTo("false");
			}
		}
		assertThat(received).isEmpty();
	}

	private ConfigurableApplicationContext start(String profile, String... settings) {
		var application = new SpringApplication(OnlyMonitoring.class);
		application.setWebApplicationType(WebApplicationType.NONE);
		application.setAdditionalProfiles(profile);
		application.setDefaultProperties(Map.of("SPRING_DATASOURCE_URL", "jdbc:postgresql://127.0.0.1:1/none", "SPRING_DATASOURCE_USERNAME", "none",
				"SPRING_DATASOURCE_PASSWORD", "none", "SUPABASE_URL", "http://127.0.0.1:1", "APP_RELEASE", "abc123"));
		var arguments = new java.util.ArrayList<>(List.of("--ana.monitoring.new-relic-endpoint=http://127.0.0.1:" + server.getAddress().getPort()));
		arguments.addAll(List.of(settings));
		return application.run(arguments.toArray(String[]::new));
	}
}
