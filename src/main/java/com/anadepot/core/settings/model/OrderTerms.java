package com.anadepot.core.settings.model;

import com.anadepot.core.shared.FieldValidationException;
import com.anadepot.core.shared.FieldValidationException.FieldIssue;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The store's order conditions as PUBLISHED: a version label (what the order records as accepted) and where the text can be read. The legal TEXT is not stored here: it is written
 * and owned by the business. No terms published means customers are not asked to accept anything and ordering is never blocked by it; once published, the backend REQUIRES the
 * acceptance on every order.
 */
public record OrderTerms(String version, String url, Long storedVersion, Instant updatedAt, UUID updatedBy, Source source) {

	public enum Source {
		/** Published by the owner in the administration. */
		STORE,
		/** Supplied by deployment configuration ({@code ANA_TERMS_VERSION}); the administration can replace it. */
		CONFIGURATION,
		NONE
	}

	private static final Pattern LABEL = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} ._-]{0,39}");

	public static OrderTerms none() {
		return new OrderTerms(null, null, null, null, null, Source.NONE);
	}

	public boolean published() {
		return version != null;
	}

	/** Validates what an owner publishes: a short label and an optional link (an https URL, or a path of this site such as {@code /info/terms}). */
	public static OrderTerms validated(String version, String url) {
		var issues = new java.util.ArrayList<FieldIssue>();
		var label = version == null ? "" : version.strip();
		if (label.isEmpty()) {
			issues.add(new FieldIssue("version", "required"));
		} else if (!LABEL.matcher(label).matches()) {
			issues.add(new FieldIssue("version", "invalid"));
		}
		var link = url == null || url.isBlank() ? null : url.strip();
		if (link != null && (link.length() > 300 || !(Pattern.matches("/(?![/\\\\])[^\\s]*", link) || Pattern.matches("https://[^\\s/]+[^\\s]*", link)))) {
			issues.add(new FieldIssue("url", "invalid"));
		}
		if (!issues.isEmpty()) {
			throw new FieldValidationException(List.copyOf(issues));
		}
		return new OrderTerms(label, link, null, null, null, Source.STORE);
	}
}
