package com.anadepot.core.settings.model;

import com.anadepot.core.shared.LocalizedText;
import java.util.List;

/**
 * Business defaults for a store that has not filled a setting yet. Applied when a value is missing.
 * A saved non-empty value is kept. Address, phone and e-mail are never invented.
 * Existing reservations keep the pickup snapshot and deadline stored on them; these defaults affect only new reads and newly ready reservations.
 */
public final class StoreDefaults {

	public static final String STORE_NAME = "Ana Dépôt";

	private StoreDefaults() {
	}

	/** Monday–Friday 08:00–17:00, Saturday 08:00–13:00, Sunday closed. A proposal until the owner saves other hours. */
	public static List<DaySchedule> openingHours() {
		return List.of(
				day(1, true, "08:00", "17:00"),
				day(2, true, "08:00", "17:00"),
				day(3, true, "08:00", "17:00"),
				day(4, true, "08:00", "17:00"),
				day(5, true, "08:00", "17:00"),
				day(6, true, "08:00", "13:00"),
				day(7, false, "", ""));
	}

	public static boolean openingHoursAreDefault(PickupSettings settings) {
		return settings.location().schedule().equals(openingHours());
	}

	/**
	 * Fills only what is missing. {@code version == null} means the owner has never saved: pickup is offered as enabled,
	 * but reservations stay blocked until an address and phone exist ({@link PickupSettings#availability()}).
	 * <p>
	 * The hold period is NOT filled: {@code holdPeriodDays} stays the store's own number, or null when it set none, so the admin screen can say that the
	 * approved default applies and a save never turns the default into a stored number (D6). {@code defaultHoldDays} (the approved default, 3) is only
	 * used to word the default customer texts with the number of days that actually applies.
	 */
	public static PickupSettings apply(PickupSettings stored, int defaultHoldDays) {
		if (defaultHoldDays < 1) {
			throw new IllegalArgumentException("defaultHoldDays must be at least 1");
		}
		var base = stored == null ? PickupSettings.notConfigured() : stored;
		int heldDays = base.holdPeriodDays() != null && base.holdPeriodDays() > 0 ? base.holdPeriodDays() : defaultHoldDays;
		var daysFr = heldDays == 1 ? "1 jour" : heldDays + " jours";
		var daysHt = heldDays + " jou";
		var location = base.location();
		var schedule = location.schedule().isEmpty() ? openingHours() : location.schedule();
		var filledLocation = new PickupLocation(
				location.storeName().isBlank() ? STORE_NAME : location.storeName(),
				location.addressLine(),
				location.city(),
				location.region(),
				location.country(),
				location.postalCode(),
				location.phone(),
				location.email(),
				location.additionalLocationInfo(),
				schedule,
				orDefault(location.closureInfo(), text(
						"En cas de fermeture exceptionnelle, le magasin vous préviendra avant votre passage.",
						"Si magazen an fèmen yon jou ki pa abitye, n ap avèti w anvan ou vini.")));
		var instructions = base.instructions();
		var filledInstructions = new PickupInstructions(
				orDefault(instructions.general(), text(
						"Apportez votre référence de réservation. Le paiement se fait au moment du retrait, sauf indication contraire du magasin.",
						"Pot referans rezèvasyon ou. Peman an fèt lè w vin pran pwodwi yo, sof si magazen an di yon lòt bagay.")),
				orDefault(instructions.contact(), text(
						"Pour une question sur votre réservation, contactez le magasin avec votre référence.",
						"Si w gen yon kesyon sou rezèvasyon ou, kontakte magazen an ak referans ou.")),
				orDefault(instructions.accepted(), text(
						"Votre réservation est acceptée. Le magasin prépare les produits et vous écrit lorsqu'ils sont prêts.",
						"Nou aksepte rezèvasyon ou. Magazen an ap prepare pwodwi yo epi l ap ekri w lè yo pare.")),
				orDefault(instructions.ready(), text(
						"Vos produits sont prêts. Vous pouvez venir les retirer pendant les heures d'ouverture. La réservation est conservée " + daysFr + " après ce message.",
						"Pwodwi yo pare. Ou ka vin pran yo pandan lè magazen an ouvri. Rezèvasyon an kenbe pandan " + daysHt + " apre mesaj sa a.")),
				orDefault(instructions.policy(), text(
						"Une réservation prête est conservée " + daysFr + ". Passé ce délai, elle peut expirer et les produits revenir en vente.",
						"Yon rezèvasyon ki pare kenbe pandan " + daysHt + ". Apre sa, li ka ekspire epi pwodwi yo tounen disponib.")));
		boolean enabled = base.version() == null ? true : base.enabled();
		var unavailable = orDefault(base.unavailableMessage(), text(
				"Le retrait est temporairement indisponible. Les nouvelles réservations sont suspendues.",
				"Retrè a pa disponib pou kounye a. Nouvo rezèvasyon yo sispann."));
		return new PickupSettings(enabled, unavailable, filledLocation, filledInstructions, base.holdPeriodDays(), base.version(), base.updatedAt(), base.updatedBy());
	}

	private static DaySchedule day(int day, boolean open, String from, String to) {
		return new DaySchedule(day, open, from, to);
	}

	private static LocalizedText text(String fr, String ht) {
		return new LocalizedText(java.util.Map.of("fr", fr, "ht", ht));
	}

	private static LocalizedText orDefault(LocalizedText current, LocalizedText fallback) {
		return current == null || current.isEmpty() ? fallback : current;
	}
}
