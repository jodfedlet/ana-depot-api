package com.anadepot.core.delivery.model;

import java.text.Normalizer;
import java.util.Locale;

/** Comparison form of a commune or locality name: accents, case, apostrophes, hyphens and repeated spaces do not matter ("Pétion-Ville" = "petion ville"). */
public final class PlaceName {

	private PlaceName() {
	}

	public static String key(String name) {
		if (name == null) {
			return "";
		}
		var plain = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT);
		return plain.replaceAll("[^a-z0-9]+", " ").strip();
	}
}
