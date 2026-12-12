package com.anadepot.infra.notification;

import com.anadepot.core.customer.repository.AccountIdentityRepository;
import com.anadepot.core.notification.model.Notification;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.core.payment.model.PaymentMethod;
import com.anadepot.core.payment.repository.ManualPaymentRepository;
import com.anadepot.core.payment.repository.PaymentAttemptRepository;
import com.anadepot.core.payment.service.CheckoutGateway;
import com.anadepot.core.payment.service.OnlinePaymentService;
import com.anadepot.core.payment.service.PaymentAdminService;
import com.anadepot.core.reservation.model.Reservation;
import com.anadepot.core.reservation.model.ReservationStatus;
import com.anadepot.core.reservation.repository.ReservationRepository;
import com.anadepot.core.settings.model.PickupSettings;
import com.anadepot.core.staff.repository.StaffRepository;
import com.anadepot.core.settings.service.StoreSettingsService;
import com.anadepot.infra.persistence.Json;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds what a message may show, at SEND time, from the committed records (never from the browser, never from a stale copy in the queue): the reservation's own snapshots, the payments
 * actually recorded, the pickup details as snapshotted on the reservation, and which payment methods exist right now. Read-only.
 */
@Component
class NotificationContentAssembler {

	/** The view plus the address to write to (resolved from the reservation's contact snapshot; it is not part of the view). */
	record Assembled(EmailView view, String to) {
	}

	private final ReservationRepository reservations;
	private final PaymentAdminService payments;
	private final PaymentAttemptRepository attempts;
	private final StoreSettingsService settings;
	private final OnlinePaymentService online;
	private final MailProperties mail;
	private final AccountIdentityRepository accounts;
	private final StaffRepository staff;
	private final ManualPaymentRepository manualPayments;

	private final com.anadepot.core.settings.service.CheckoutSettingsService checkout;

	NotificationContentAssembler(ReservationRepository reservations, PaymentAdminService payments, PaymentAttemptRepository attempts, StoreSettingsService settings,
			OnlinePaymentService online, MailProperties mail, AccountIdentityRepository accounts, StaffRepository staff, ManualPaymentRepository manualPayments,
			com.anadepot.core.settings.service.CheckoutSettingsService checkout) {
		this.checkout = checkout;
		this.manualPayments = manualPayments;
		this.accounts = accounts;
		this.staff = staff;
		this.reservations = reservations;
		this.payments = payments;
		this.attempts = attempts;
		this.settings = settings;
		this.online = online;
		this.mail = mail;
	}

	@Transactional(readOnly = true)
	Assembled assemble(Notification n) {
		if (n.type().isAccount()) {
			return assembleAccount(n);
		}
		var r = reservations.findById(n.reservationId()).orElseThrow(() -> new MailFailure("data_missing", true, null));
		var locale = com.anadepot.core.shared.Languages.of(n.locale());
		var sentence = expectedStatus(n.type());
		if (sentence != null && r.status() != sentence) {
			// the message announces a state the reservation is no longer in (for example "ready" after it was already collected): never send a statement that is not true any more
			if (!(n.type() == NotificationType.RESERVATION_CONFIRMED && (r.status() == ReservationStatus.PREPARING || r.status() == ReservationStatus.READY_FOR_PICKUP || r.status() == ReservationStatus.COLLECTED))) {
				throw new MailFailure("state_changed", true, null);
			}
		}
		var lines = new ArrayList<EmailView.Line>();
		for (var l : r.lines()) {
			lines.add(new EmailView.Line(l.productName(), l.variantLabel(), l.quantity(), l.unit().name(), EmailFormat.money(l.unitPrice(), locale), EmailFormat.money(l.lineTotal(), locale), l.pricingKind().name()));
		}
		var totals = new ArrayList<EmailView.Total>();
		r.totals().amounts().stream().sorted(java.util.Comparator.comparing(m -> m.currency().name())).forEach(m -> totals.add(new EmailView.Total(m.currency().name(), EmailFormat.money(m, locale))));
		var balances = new ArrayList<EmailView.Balance>();
		r.balances().values().stream().sorted(java.util.Comparator.comparing(b -> b.total().currency().name()))
				.forEach(b -> balances.add(new EmailView.Balance(b.total().currency().name(), EmailFormat.money(b.total(), locale), EmailFormat.money(b.paid(), locale), EmailFormat.money(b.due(), locale), !b.due().isPositive())));

		var pickupSettings = settings.getPickup();
		var pickup = r.delivery() == null ? pickupOf(r, locale) : null;
		var support = supportOf(pickupSettings, pickup);

		var paymentList = new ArrayList<EmailView.Payment>();
		EmailView.Payment payment = null;
		var views = payments.forReservation(r.id());
		for (var v : views) {
			if (v.reversed()) {
				continue;   // a corrected payment is not shown as money received
			}
			var p = new EmailView.Payment(v.payment().amount().currency().name(), EmailFormat.money(v.payment().amount(), locale), methodKey(v.payment().method()), EmailFormat.date(v.payment().receivedAt(), locale));
			paymentList.add(p);
			if (n.paymentId() != null && n.paymentId().equals(v.payment().id())) {
				payment = p;
			}
		}
		if (n.type() == NotificationType.PAYMENT_RECEIVED && payment == null) {
			throw new MailFailure("payment_not_found", true, null);   // never a receipt for money that is not in the ledger (or was reversed)
		}
		EmailView.Attempt attempt = null;
		if (n.attemptId() != null && !n.type().isManualPayment()) {
			var a = attempts.find(n.attemptId()).orElseThrow(() -> new MailFailure("data_missing", true, null));
			attempt = new EmailView.Attempt(a.amount().currency().name(), EmailFormat.money(a.amount(), locale));
		}
		var pickupOpen = pickupSettings.availability() == PickupSettings.Availability.AVAILABLE;
		var cardAvailable = (pickupOpen || r.delivery() != null) && online.availability() == CheckoutGateway.Availability.AVAILABLE && !online.availableCurrencies().isEmpty();
		var base = mail.webBaseUrl() == null ? "" : mail.webBaseUrl().strip().replaceAll("/+$", "");
		// the site has one address per page: `lang` tells it which language this message was written in
		var trackUrl = base.isEmpty() ? null : base + "/reservations?lang=" + locale;
		var firstName = greetingName(r.contact().firstName());
		var view = new EmailView(locale, r.reference(), firstName, EmailFormat.date(r.createdAt(), locale), lines, totals, balances, pickup, trackUrl, reasonKey(n.type(), r), paymentList, payment,
				attempt, cardAvailable, pickupOpen && checkout.get().cashAtPickup(), support, blankToNull(mail.termsUrl()), blankToNull(mail.privacyUrl()), mail.fromName(), r.expiresAt() == null ? null : EmailFormat.date(r.expiresAt(), locale));
		var d = r.delivery();
		if (d != null) {
			var a = d.address();
			var directions = java.util.stream.Stream.of(a.landmark(), a.directions()).filter(s -> s != null && !s.isBlank()).collect(java.util.stream.Collectors.joining(" — "));
			view = view.withDelivery(new EmailView.Delivery(place(a, locale), directions.isEmpty() ? null : directions, EmailFormat.money(d.fee(), locale), d.minDays(), d.maxDays(),
					r.paymentMethod() == PaymentMethod.CASH_ON_DELIVERY));
		}
		if (n.type().isManualPayment()) {
			view = view.withManual(manualSection(n, r, locale));
		}
		return new Assembled(view, r.contact().email());
	}

	/**
	 * A MonCash / NatCash message is built from the history EVENT it announces (reason as recorded then) and the payment's own snapshot (method, amount, the number the customer was shown).
	 * It never depends on the payment's CURRENT state: a rejection is still reported if the customer already sent a new receipt. It never prints a reason where the type does not carry one.
	 */
	private EmailView.ManualPayment manualSection(Notification n, Reservation r, String locale) {
		var event = manualPayments.findEvent(n.attemptId()).orElseThrow(() -> new MailFailure("data_missing", true, null));
		var payment = manualPayments.find(event.manualPaymentId()).filter(p -> p.reservationId().equals(r.id())).orElseThrow(() -> new MailFailure("data_missing", true, null));
		boolean instructions = n.type() == NotificationType.MANUAL_PAYMENT_INSTRUCTIONS;
		boolean reason = n.type() == NotificationType.MANUAL_PAYMENT_REJECTED || n.type() == NotificationType.MANUAL_PAYMENT_RESUBMISSION_REQUESTED;
		if (instructions && payment.status() == com.anadepot.core.payment.model.ManualPaymentStatus.CANCELLED) {
			throw new MailFailure("state_changed", true, null);   // the reservation ended before the customer could use these instructions
		}
		return new EmailView.ManualPayment(methodKey(payment.method()), EmailFormat.money(payment.expected(), locale), instructions ? EmailFormat.phone(payment.recipientPhone()) : null,
				reason ? event.reason() : null, payment.resubmissionAllowed());
	}

	/**
	 * An account message: the address and the name come from the person's account at send time (never stored in the queue). A welcome that announces a staff role is only true while
	 * that role is still held; otherwise it is SUPERSEDED, not sent.
	 */
	private Assembled assembleAccount(Notification n) {
		var account = accounts.find(n.accountId()).orElseThrow(() -> new MailFailure("data_missing", true, null));
		var locale = com.anadepot.core.shared.Languages.of(n.locale());
		String roleKey = null;
		String path = "/account";
		if (n.type() == NotificationType.STAFF_WELCOME || n.type() == NotificationType.ADMIN_WELCOME) {
			var member = staff.findMember(n.accountId()).filter(m -> m.active()).orElseThrow(() -> new MailFailure("state_changed", true, null));
			roleKey = "email.role." + member.role().name();
			path = "/admin";
		}
		var base = mail.webBaseUrl() == null ? "" : mail.webBaseUrl().strip().replaceAll("/+$", "");
		var action = base.isEmpty() ? null : base + path + "?lang=" + locale;
		var pickup = settings.getPickup();
		var location = pickup.availability() == PickupSettings.Availability.AVAILABLE ? pickup.location() : null;
		var support = new EmailView.Support(location == null ? null : location.email(), location == null ? null : location.phone());
		var name = account.displayName() == null ? "" : account.displayName().strip();
		var view = EmailView.account(locale, name, roleKey, action, support, blankToNull(mail.termsUrl()), blankToNull(mail.privacyUrl()), mail.fromName());
		return new Assembled(view, account.email());
	}

	/** The reservation status a message may only be sent for; null = any (payment messages describe money, not the reservation state). */
	private static ReservationStatus expectedStatus(NotificationType t) {
		return switch (t) {
			case RESERVATION_SUBMITTED -> null;           // always true once the reservation exists, whatever happened since
			case RESERVATION_CONFIRMED -> ReservationStatus.CONFIRMED;
			case RESERVATION_REJECTED -> ReservationStatus.REJECTED;
			case RESERVATION_PREPARING -> ReservationStatus.PREPARING;
			case RESERVATION_READY_FOR_PICKUP -> ReservationStatus.READY_FOR_PICKUP;
			case RESERVATION_COLLECTED -> ReservationStatus.COLLECTED;
			case RESERVATION_OUT_FOR_DELIVERY -> ReservationStatus.READY_FOR_PICKUP;   // "on its way" is not sent once delivered or cancelled
			case RESERVATION_DELIVERY_FAILED -> ReservationStatus.READY_FOR_PICKUP;    // "could not deliver" is not sent once the order was cancelled or delivered meanwhile
			case RESERVATION_CANCELLED -> ReservationStatus.CANCELLED;
			case RESERVATION_EXPIRED -> ReservationStatus.EXPIRED;
			case RESERVATION_EXPIRING -> ReservationStatus.READY_FOR_PICKUP;   // a reminder to collect is only true while it is still waiting
			default -> null;
		};
	}

	/** Only the machine code of a rejection, translated by the template. A staff-written note or cancellation reason is never shown to the customer. */
	private static String reasonKey(NotificationType type, Reservation r) {
		if (type != NotificationType.RESERVATION_REJECTED) {
			return null;
		}
		return r.history().stream().filter(h -> h.to() == ReservationStatus.REJECTED).reduce((a, b) -> b).map(h -> h.reasonCode()).filter(c -> c != null && c.matches("[A-Z_]{3,40}")).orElse("OTHER");
	}

	private static String methodKey(PaymentMethod m) {
		return switch (m) {
			case STRIPE_CHECKOUT -> "email.method.card";
			case CASH_ON_DELIVERY -> "email.method.cashOnDelivery";
			case MONCASH -> "email.method.moncash";
			case NATCASH -> "email.method.natcash";
			default -> "email.method.cash";
		};
	}

	/**
	 * One line, most precise first. Haiti: street, building, locality, communal section, commune, department (dataset names, the same in every language). Elsewhere: street, building,
	 * district, city, region, postal code and the country's name in the message's language (Creole has no country names in the JDK: French ones).
	 */
	static String place(com.anadepot.core.delivery.model.DeliveryAddress a, String locale) {
		var h = a.haiti();
		var parts = h != null
				? java.util.stream.Stream.of(a.street(), a.addressLine2(), a.locality(), h.section(), h.commune(), h.departmentName() != null ? h.departmentName() : departmentName(h.department()))
				: java.util.stream.Stream.of(a.street(), a.addressLine2(), a.district(), a.city(), a.region(), a.postalCode(),
						java.util.Locale.of("", a.country()).getDisplayCountry(java.util.Locale.forLanguageTag("ht".equals(locale) ? "fr" : locale)));
		return parts.filter(s -> s != null && !s.isBlank()).collect(java.util.stream.Collectors.joining(", "));
	}

	/** NORD_EST -> "Nord-Est" (orders recorded without the dataset's name). */
	private static String departmentName(com.anadepot.core.delivery.model.HaitiDepartment d) {
		if (d == com.anadepot.core.delivery.model.HaitiDepartment.GRAND_ANSE) {
			return "Grande'Anse";
		}
		return java.util.Arrays.stream(d.name().split("_")).map(w -> w.charAt(0) + w.substring(1).toLowerCase(java.util.Locale.ROOT)).collect(java.util.stream.Collectors.joining("-"));
	}

	/**
	 * SEC-012: a guest's first name is unverified text that we put in a store-branded e-mail sent to an unverified address. Only a plausible name is used: letters (any script),
	 * combining marks, spaces, apostrophes and hyphens, at most 40 characters. Anything else (a link, a domain, an address, digits, a sentence) gets the generic greeting.
	 * Templates still escape it.
	 */
	static String greetingName(String raw) {
		if (raw == null) {
			return "";
		}
		var name = raw.strip().replaceAll("\\s+", " ");
		if (name.isEmpty() || name.length() > 40 || !GREETING_NAME.matcher(name).matches()) {
			return "";
		}
		return name;
	}

	private static final java.util.regex.Pattern GREETING_NAME = java.util.regex.Pattern.compile("[\\p{L}\\p{M}][\\p{L}\\p{M} '\u2019-]*");

	private static String blankToNull(String s) {
		return s == null || s.isBlank() ? null : s.strip();
	}

	/** The pickup details AS SNAPSHOTTED on the reservation (a later change of the store's settings never rewrites what the customer was promised). */
	@SuppressWarnings("unchecked")
	private static EmailView.Pickup pickupOf(Reservation r, String locale) {
		var json = r.pickupSnapshotJson();
		if (json == null || json.isBlank()) {
			return null;
		}
		Map<String, Object> snap = Json.readMap(json);
		var loc = snap.get("location") instanceof Map<?, ?> m ? (Map<String, Object>) m : null;
		if (loc == null || str(loc.get("storeName")).isEmpty()) {
			return null;
		}
		var address = String.join(", ", List.of(str(loc.get("addressLine")), str(loc.get("city")), str(loc.get("region"))).stream().filter(s -> !s.isEmpty()).toList());
		var hours = new ArrayList<String>();
		if (loc.get("schedule") instanceof List<?> days) {
			for (var d : days) {
				if (d instanceof Map<?, ?> dm && dm.get("day") instanceof Number num) {
					var open = Boolean.TRUE.equals(dm.get("open"));
					hours.add(EmailFormat.day(num.intValue(), locale) + " : " + (open ? str(dm.get("from")) + " – " + str(dm.get("to")) : ("ht".equals(locale) ? "Fèmen" : "en".equals(locale) ? "Closed" : "Fermé")));
				}
			}
		}
		var instructions = snap.get("instructions") instanceof Map<?, ?> im ? (Map<String, Object>) im : Map.<String, Object>of();
		return new EmailView.Pickup(str(loc.get("storeName")), address, str(loc.get("phone")), str(loc.get("email")), hours, localized(loc.get("additionalLocationInfo"), locale),
				joinNonEmpty(localized(instructions.get("general"), locale), localized(instructions.get("ready"), locale)));
	}

	private static EmailView.Support supportOf(PickupSettings current, EmailView.Pickup snapshot) {
		var l = current.availability() == PickupSettings.Availability.AVAILABLE ? current.location() : null;
		var email = l != null ? l.email() : snapshot != null ? snapshot.email() : null;
		var phone = l != null ? l.phone() : snapshot != null ? snapshot.phone() : null;
		return new EmailView.Support(email, phone);
	}

	@SuppressWarnings("unchecked")
	private static String localized(Object value, String locale) {
		if (value instanceof Map<?, ?> m) {
			var map = (Map<String, Object>) m;
			var text = str(map.get(locale));
			return text.isEmpty() ? str(map.get("fr")) : text;
		}
		return "";
	}

	private static String joinNonEmpty(String... parts) {
		return String.join(" ", java.util.Arrays.stream(parts).filter(s -> s != null && !s.isEmpty()).toList());
	}

	private static String str(Object o) {
		return o == null ? "" : String.valueOf(o).strip();
	}
}
