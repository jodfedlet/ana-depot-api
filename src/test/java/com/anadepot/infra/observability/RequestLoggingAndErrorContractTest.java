package com.anadepot.infra.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.anadepot.infra.ApiTestSupport;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * The per-request log line and the public error contract, against the REAL filter chain:
 * every request is logged once with correlation id, method, path, status and duration; a failed one also with its error {@code code};
 * an unexpected exception is logged WITH its stack trace on the server and reaches the client as a generic problem that carries only the correlation id.
 */
@Import(RequestLoggingAndErrorContractTest.Failing.class)
class RequestLoggingAndErrorContractTest extends ApiTestSupport {

	/** Test-only endpoints (under /api/v1/admin so the real security rules apply: staff OWNER only, because they are unlisted). */
	@TestConfiguration
	static class Failing {
		@Bean
		FailingController failingController() {
			return new FailingController();
		}
	}

	@RestController
	static class FailingController {
		@GetMapping("/api/v1/admin/_diagnostics/boom")
		String boom() {
			throw new IllegalStateException("secret-internal-detail: jdbc:postgresql://db.internal:5432/ana password=hunter2");
		}

		@GetMapping("/api/v1/admin/_diagnostics/db")
		String db() {
			throw new DataIntegrityViolationException("ERROR: duplicate key value violates unique constraint \"uk_staff_email\"\n  Detail: Key (email)=(someone@example.test) already exists.");
		}
	}

	private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
	private Logger root;

	@BeforeEach
	void capture() {
		root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
		root.setLevel(Level.DEBUG);
		logs.start();
		root.addAppender(logs);
	}

	@AfterEach
	void release() {
		root.detachAppender(logs);
		logs.stop();
		root.setLevel(Level.INFO);
	}

	private ILoggingEvent requestLine(String id) {
		return List.copyOf(logs.list).stream().filter(e -> e.getLoggerName().equals("anadepot.request")).filter(e -> e.getFormattedMessage().contains("correlationId=" + id)).findFirst()
				.orElseThrow(() -> new AssertionError("no request log line for " + id));
	}

	@Test
	void aSuccessfulRequestIsLoggedOnceWithIdMethodPathStatusAndDurationAndNoErrorCode() throws Exception {
		var id = "corr-" + UUID.randomUUID();
		mvc.perform(MockMvcRequestBuilders.get("/api/v1/products").param("q", "private-search-term").header("X-Correlation-Id", id)).andExpect(status().isOk());
		var line = requestLine(id);
		assertThat(line.getLevel()).isEqualTo(Level.INFO);
		assertThat(line.getFormattedMessage()).contains("correlationId=" + id, "method=GET", "path=/api/v1/products", "status=200", "durationMs=").doesNotContain("code=").doesNotContain("private-search-term");
	}

	@Test
	void aMissingResourceIsLoggedWithItsStableErrorCode() throws Exception {
		var id = "corr-" + UUID.randomUUID();
		mvc.perform(MockMvcRequestBuilders.get("/api/v1/products/" + UUID.randomUUID()).header("X-Correlation-Id", id)).andExpect(status().isNotFound()).andExpect(jsonPath("$.correlationId").value(id));
		assertThat(requestLine(id).getFormattedMessage()).contains("status=404", "code=");
	}

	@Test
	void authenticationAndAuthorizationFailuresAreLoggedWithTheirCodeAndCarryTheCorrelationIdInTheBody() throws Exception {
		var anonymous = "corr-" + UUID.randomUUID();
		mvc.perform(MockMvcRequestBuilders.get("/api/v1/admin/reservations").header("X-Correlation-Id", anonymous))
				.andExpect(status().isUnauthorized()).andExpect(header().string("X-Correlation-Id", anonymous))
				.andExpect(jsonPath("$.code").value("unauthenticated")).andExpect(jsonPath("$.correlationId").value(anonymous));
		assertThat(requestLine(anonymous).getFormattedMessage()).contains("status=401", "code=unauthenticated");

		var customer = "corr-" + UUID.randomUUID();
		mvc.perform(MockMvcRequestBuilders.get("/api/v1/admin/reservations").header("X-Correlation-Id", customer).header("Authorization", "Bearer " + token(UUID.randomUUID())))
				.andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("forbidden")).andExpect(jsonPath("$.correlationId").value(customer));
		assertThat(requestLine(customer).getFormattedMessage()).contains("status=403", "code=forbidden");
	}

	@Test
	void anUnexpectedExceptionIsLoggedWithItsStackOnTheServerAndNeverLeaksToTheClient() throws Exception {
		var id = "corr-" + UUID.randomUUID();
		var body = mvc.perform(MockMvcRequestBuilders.get("/api/v1/admin/_diagnostics/boom").param("token", "query-secret").header("X-Correlation-Id", id).header("Authorization", "Bearer " + newStaffToken()))
				.andExpect(status().isInternalServerError()).andExpect(header().string("X-Correlation-Id", id))
				.andExpect(jsonPath("$.code").value("internal_error")).andExpect(jsonPath("$.correlationId").value(id))
				.andReturn().getResponse().getContentAsString();
		assertThat(body).as("nothing internal reaches the client").doesNotContain("secret-internal-detail").doesNotContain("hunter2").doesNotContain("jdbc:").doesNotContain("IllegalStateException").doesNotContain("at com.").doesNotContain("stackTrace");

		var unexpected = List.copyOf(logs.list).stream().filter(e -> e.getLevel() == Level.ERROR && e.getFormattedMessage().startsWith("Unexpected error")).findFirst().orElseThrow();
		assertThat(unexpected.getFormattedMessage()).contains("correlationId=" + id, "method=GET", "path=/api/v1/admin/_diagnostics/boom", "IllegalStateException").doesNotContain("query-secret");
		assertThat(ThrowableProxyUtil.asString(unexpected.getThrowableProxy())).as("the server log keeps the real cause and the stack").contains("secret-internal-detail", "FailingController.boom");

		var line = requestLine(id);
		assertThat(line.getLevel()).isEqualTo(Level.ERROR);
		assertThat(line.getFormattedMessage()).contains("status=500", "code=internal_error").doesNotContain("query-secret");
	}

	@Test
	void aDatabaseErrorIsReportedAsAGenericConflictWithoutConstraintNamesOrValues() throws Exception {
		var id = "corr-" + UUID.randomUUID();
		var body = mvc.perform(MockMvcRequestBuilders.get("/api/v1/admin/_diagnostics/db").header("X-Correlation-Id", id).header("Authorization", "Bearer " + newStaffToken()))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("data_conflict")).andExpect(jsonPath("$.correlationId").value(id))
				.andReturn().getResponse().getContentAsString();
		assertThat(body).doesNotContain("uk_staff_email").doesNotContain("someone@example.test").doesNotContain("duplicate key");
		assertThat(requestLine(id).getFormattedMessage()).contains("status=409", "code=data_conflict");
	}

	@Test
	void everyErrorResponseIsProblemJsonWithCodeAndCorrelationId() throws Exception {
		for (var path : List.of("/api/v1/products/not-a-uuid", "/api/v1/nope")) {
			var id = "corr-" + UUID.randomUUID();
			mvc.perform(MockMvcRequestBuilders.get(path).header("X-Correlation-Id", id).header("Authorization", "Bearer " + newStaffToken()))
					.andExpect(status().is4xxClientError()).andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("problem+json")))
					.andExpect(jsonPath("$.code").isNotEmpty()).andExpect(jsonPath("$.correlationId").value(id));
		}
	}
}
