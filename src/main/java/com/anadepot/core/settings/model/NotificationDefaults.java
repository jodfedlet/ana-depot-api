package com.anadepot.core.settings.model;

/**
 * Customer messages go by e-mail. When the store has not chosen a channel, e-mail is used.
 * A saved channel is returned unchanged and is never rewritten at startup.
 * Only e-mail is delivered today: a missing or invalid address is recorded as skipped, never as sent.
 */
public final class NotificationDefaults {

	public static final String EMAIL = "EMAIL";

	private NotificationDefaults() {
	}

	/** The channel to show and to use. Blank means the store has not chosen one, so e-mail applies. */
	public static String channel(String stored) {
		if (stored == null || stored.isBlank()) {
			return EMAIL;
		}
		return stored.strip();
	}

	/** True when a channel was actually saved. The default is not written back. */
	public static boolean customized(String stored) {
		return stored != null && !stored.isBlank();
	}
}
