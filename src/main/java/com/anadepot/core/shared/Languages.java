package com.anadepot.core.shared;

import java.util.List;

/**
 * The languages a person may use: French, Haitian Creole and English. A reservation, an account preference and every message sent about them carry one of these.
 * The store writes its own content in French and Creole only; English readers see the French text ({@link LocalizedText#in}).
 */
public final class Languages {

	public static final List<String> SUPPORTED = List.of("fr", "ht", "en");
	/** Used for a person who never chose a language: the store's first language. */
	public static final String DEFAULT = "fr";

	private Languages() {
	}

	public static String of(String code) {
		return code != null && SUPPORTED.contains(code) ? code : DEFAULT;
	}
}
