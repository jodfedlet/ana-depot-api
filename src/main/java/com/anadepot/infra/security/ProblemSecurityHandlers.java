package com.anadepot.infra.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

/** 401/403 as problem+json. Deliberately generic: never says WHY a token was rejected. */
@Component
public class ProblemSecurityHandlers implements AuthenticationEntryPoint, AccessDeniedHandler {

	@Override
	public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException ex) throws IOException {
		write(request, response, 401, "Unauthorized", "unauthenticated", "Authentication is required.");
		response.setHeader("WWW-Authenticate", "Bearer");
	}

	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException ex) throws IOException {
		var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
		boolean mfa = auth != null && auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals(StaffAuthoritiesConverter.MFA_REQUIRED));
		boolean suspended = auth != null && auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals(StaffAuthoritiesConverter.ACCOUNT_SUSPENDED));
		if (suspended) {
			write(request, response, 403, "Forbidden", "account_suspended", "This account is suspended. Contact the store.");
		} else if (mfa) {
			write(request, response, 403, "Forbidden", "mfa_required", "A second verification step is required before using the administration.");
		} else {
			write(request, response, 403, "Forbidden", "forbidden", "You are not allowed to perform this operation.");
		}
	}

	private static String correlation(HttpServletResponse response) {
		var id = response.getHeader(com.anadepot.infra.web.CorrelationIdFilter.HEADER);
		return id == null ? "" : ",\"correlationId\":\"" + id + "\"";
	}

	private static void write(HttpServletRequest request, HttpServletResponse response, int status, String title, String code, String detail) throws IOException {
		com.anadepot.infra.web.RequestErrorCode.record(request, code);
		// the correlation id is echoed in the body too, so a person who only sees the page can quote it (the header is set by CorrelationIdFilter)
		response.setStatus(status);
		response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		response.setCharacterEncoding("UTF-8");
		response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title + "\",\"status\":" + status + ",\"code\":\"" + code + "\",\"detail\":\"" + detail + "\"" + correlation(response) + "}");
	}
}
