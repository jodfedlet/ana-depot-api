package com.anadepot.infra.notification;

import com.anadepot.core.shared.money.Money;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;

/** Formatting for e-mails: French and Haitian Creole share number layout, English uses its own; month and day names are written out because the JDK has no Haitian Creole locale. */
final class EmailFormat {

	static final ZoneId STORE_ZONE = ZoneId.of("America/Port-au-Prince");
	private static final String[] MONTHS_FR = { "janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre", "novembre", "décembre" };
	private static final String[] MONTHS_HT = { "janvye", "fevriye", "mas", "avril", "me", "jen", "jiyè", "out", "septanm", "oktòb", "novanm", "desanm" };
	private static final String[] MONTHS_EN = { "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December" };
	private static final String[] DAYS_EN = { "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday" };
	private static final String[] DAYS_FR = { "Lundi", "Mardi", "Mercredi", "Jeudi", "Vendredi", "Samedi", "Dimanche" };
	private static final String[] DAYS_HT = { "Lendi", "Madi", "Mèkredi", "Jedi", "Vandredi", "Samdi", "Dimanch" };

	private EmailFormat() {
	}

	/** "25 000,00 HTG" ("25,000.00 HTG" in English): the amount with its own ISO code. Never converted, never added to another currency. */
	static String money(Money m, String locale) {
		var english = "en".equals(locale);
		var symbols = new DecimalFormatSymbols(english ? Locale.US : Locale.FRANCE);
		symbols.setGroupingSeparator(english ? ',' : ' ');
		symbols.setDecimalSeparator(english ? '.' : ',');
		var f = new DecimalFormat("#,##0.00", symbols);
		return f.format(m.amount()) + " " + m.currency().name();
	}

	/** "+509 3712 3456" from the canonical "+50937123456"; anything else is printed as stored. */
	static String phone(String canonical) {
		if (canonical != null && canonical.matches("\\+509[0-9]{8}")) {
			return "+509 " + canonical.substring(4, 8) + " " + canonical.substring(8);
		}
		return canonical;
	}

	static String date(Instant at, String locale) {
		var d = at.atZone(STORE_ZONE);
		var months = "ht".equals(locale) ? MONTHS_HT : "en".equals(locale) ? MONTHS_EN : MONTHS_FR;
		return d.getDayOfMonth() + " " + months[d.getMonthValue() - 1] + " " + d.getYear();
	}

	/** ISO day number 1 = Monday ... 7 = Sunday, as stored in the pickup schedule. */
	static String day(int isoDay, String locale) {
		var names = "ht".equals(locale) ? DAYS_HT : "en".equals(locale) ? DAYS_EN : DAYS_FR;
		return names[Math.floorMod(isoDay - 1, 7)];
	}
}
