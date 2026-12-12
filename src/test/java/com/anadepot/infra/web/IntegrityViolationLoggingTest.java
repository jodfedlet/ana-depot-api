package com.anadepot.infra.web;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

/** SEC-014 regression: a unique-key conflict is logged by constraint name and SQL state, never with PostgreSQL's detail, which quotes the conflicting values. */
class IntegrityViolationLoggingTest {

	@Test
	void theConflictingValueNeverReachesTheLog() {
		var pg = new org.postgresql.util.PSQLException("ERROR: duplicate key value violates unique constraint \"customers_email_uq\"\n  Detail: Key (email)=(marie.secret@example.test) already exists.",
				org.postgresql.util.PSQLState.UNIQUE_VIOLATION);
		var hibernate = new org.hibernate.exception.ConstraintViolationException("could not execute statement", pg, "customers_email_uq");
		var e = new DataIntegrityViolationException("could not execute statement; constraint [customers_email_uq]", hibernate);

		var logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
		var logs = new ListAppender<ILoggingEvent>();
		logs.start();
		logger.addAppender(logs);
		try {
			var response = new GlobalExceptionHandler().integrity(e);
			assertThat(response.getStatusCode().value()).isEqualTo(409);
		} finally {
			logger.detachAppender(logs);
		}

		assertThat(logs.list).singleElement().satisfies(event -> {
			assertThat(event.getFormattedMessage()).contains("constraint=customers_email_uq", "sqlState=23505").doesNotContain("marie.secret");
			assertThat(event.getThrowableProxy()).as("no stack trace: its messages carry the values").isNull();
		});
	}

	@Test
	void anUnknownCauseIsNamedUnknown() {
		assertThat(GlobalExceptionHandler.constraintName(new DataIntegrityViolationException("x"))).isEqualTo("unknown");
		assertThat(GlobalExceptionHandler.sqlState(new DataIntegrityViolationException("x"))).isEqualTo("unknown");
	}
}
