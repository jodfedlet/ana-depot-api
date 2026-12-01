package com.anadepot.infra.web;

import com.anadepot.infra.config.MdcCorrelationContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Gives every request a correlation id: the client's {@code X-Correlation-Id} if it is well formed, else a new one.
 * It is put in the logging context, echoed in the response and copied onto audit and outbox records.
 *
 * <p>It also writes the ONE access-log line per request: {@code correlationId, method, path, status, durationMs} and, for a failed request,
 * the stable error {@code code} (see {@link RequestErrorCode}). 5xx lines are ERROR, slow requests WARN, everything else INFO.
 * The query string, headers and bodies are never logged (they can carry tokens, phone numbers or references).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

	public static final String HEADER = "X-Correlation-Id";
	private static final Logger log = LoggerFactory.getLogger("anadepot.request");
	/** A request slower than this is logged as a WARNING so slow endpoints stand out without a metrics stack. */
	static final long SLOW_REQUEST_MS = 2_000;

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
		var supplied = request.getHeader(HEADER);
		var id = supplied != null && supplied.matches("[A-Za-z0-9_\\-]{8,64}") ? supplied : UUID.randomUUID().toString();
		MDC.put(MdcCorrelationContext.MDC_KEY, id);
		response.setHeader(HEADER, id);
		long started = System.nanoTime();
		try {
			chain.doFilter(request, response);
		} finally {
			long durationMs = (System.nanoTime() - started) / 1_000_000;
			int status = response.getStatus();
			var code = RequestErrorCode.of(request);
			var line = "request correlationId={} method={} path={} status={} durationMs={}" + (code != null ? " code={}" : "");
			var args = code != null
					? new Object[] { id, request.getMethod(), request.getRequestURI(), status, durationMs, code }
					: new Object[] { id, request.getMethod(), request.getRequestURI(), status, durationMs };
			if (status >= 500) log.error(line, args);
			else if (durationMs >= SLOW_REQUEST_MS) log.warn(line + " slow=true", args);
			else log.info(line, args);
			MDC.remove(MdcCorrelationContext.MDC_KEY);
		}
	}
}
