package com.anadepot.infra.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Remembers the stable machine-readable error {@code code} of the response being written, so the one-line request log
 * ({@link CorrelationIdFilter}) can say WHY a request failed (e.g. {@code code=insufficient_stock}) without parsing bodies.
 * Every producer of an error response (exception handler, security handlers, rate limiter) records its code here.
 */
public final class RequestErrorCode {

	static final String ATTRIBUTE = "ana.errorCode";

	private RequestErrorCode() {
	}

	/** Records the code for the current request, if one is bound to this thread. Never throws. */
	public static void record(String code) {
		var attributes = RequestContextHolder.getRequestAttributes();
		if (attributes != null && code != null) {
			attributes.setAttribute(ATTRIBUTE, code, RequestAttributes.SCOPE_REQUEST);
		}
	}

	/** Records the code on an explicit request (filters and entry points that run before Spring MVC binds the request). */
	public static void record(HttpServletRequest request, String code) {
		if (request != null && code != null) {
			request.setAttribute(ATTRIBUTE, code);
		}
	}

	static String of(HttpServletRequest request) {
		var value = request.getAttribute(ATTRIBUTE);
		return value instanceof String s ? s : null;
	}
}
