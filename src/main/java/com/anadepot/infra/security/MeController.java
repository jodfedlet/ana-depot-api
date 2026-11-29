package com.anadepot.infra.security;

import com.anadepot.core.customer.model.AccountSettings;
import com.anadepot.core.customer.model.Customer;
import com.anadepot.core.customer.service.AccountService;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The APPLICATION CONTEXT of the signed-in person, according to the BACKEND: one call after sign-in (and after every token refresh) initializes the interface.
 *
 * Identity (id, e-mail) comes from the verified token. Everything else is ours: {@code staff}, {@code role} and {@code permissions} from the staff table, {@code accountStatus} and
 * {@code preferences} from {@code user_accounts}, the name from the customer profile. The frontend uses the answer to decide what to SHOW; every protected endpoint re-checks on the
 * server, and nothing the browser sends back is trusted. Answers every valid token, a suspended account included (with {@code accountStatus = SUSPENDED} and no capability).
 *
 * {@code profile.displayName} / {@code avatarUrl}: the customer profile's name when it exists; before that, the name and picture the person's sign-in provider gave (the token's
 * {@code user_metadata}), cleaned and DISPLAY ONLY. A picture is returned only as an {@code https} URL on a host listed in {@code ana.account.avatar-hosts}; the person can edit that
 * metadata, so it is never used for any decision.
 */
@RestController
@RequestMapping("/api/v1/me")
class MeController {

	record Profile(String displayName, String firstName, String lastName, String avatarUrl, boolean complete) {

		/** Personal data: never printed. */
		@Override
		public String toString() {
			return "Profile[redacted]";
		}
	}

	record Preferences(String currency, String locale) {

		static Preferences of(AccountSettings s) {
			return new Preferences(s.preferredCurrency() == null ? null : s.preferredCurrency().name(), s.preferredLocale());
		}
	}

	record MeResponse(UUID userId, String email, boolean emailVerified, boolean staff, boolean mfaRequired, boolean mfaRecovered, String role, List<String> roles, List<String> permissions, UUID customerProfileId,
			String accountStatus, Profile profile, Preferences preferences, List<String> capabilities) {
	}

	/** What the interface may OFFER. Derived here from the same facts the endpoints check; offering is never permission. */
	static final String RESERVE = "RESERVE";
	static final String OWN_RESERVATIONS = "OWN_RESERVATIONS";
	static final String EDIT_PROFILE = "EDIT_PROFILE";
	static final String EDIT_PREFERENCES = "EDIT_PREFERENCES";
	static final String ADMINISTRATION = "ADMINISTRATION";
	static final String COMPLETE_STAFF_MFA = "COMPLETE_STAFF_MFA";

	private final AccountService accounts;
	private final List<String> avatarHosts;

	MeController(AccountService accounts, @Value("${ana.account.avatar-hosts:lh3.googleusercontent.com,avatars.githubusercontent.com,cdn.discordapp.com}") List<String> avatarHosts) {
		this.accounts = accounts;
		this.avatarHosts = avatarHosts.stream().map(h -> h.strip().toLowerCase(Locale.ROOT)).filter(h -> !h.isEmpty()).toList();
	}

	@GetMapping
	MeResponse me(@AuthenticationPrincipal Jwt jwt, Authentication authentication) {
		var userId = UUID.fromString(jwt.getSubject());
		var authorities = authorities(authentication);
		boolean staff = authorities.contains(StaffAuthoritiesConverter.STAFF);
		// an active member whose session lacks the second factor: not staff yet, and the web sends them to enroll/verify
		boolean mfaRequired = authorities.contains(StaffAuthoritiesConverter.MFA_REQUIRED);
		boolean suspended = authorities.contains(StaffAuthoritiesConverter.ACCOUNT_SUSPENDED);
		var settings = accounts.settings(userId);
		var customer = accounts.profile(userId).orElse(null);
		// role and permissions come from OUR staff table (via the authorities the converter derived); a suspended account has none
		var role = authorities.stream().filter(a -> a.startsWith(StaffAuthoritiesConverter.ROLE_PREFIX)).map(a -> a.substring(StaffAuthoritiesConverter.ROLE_PREFIX.length())).findFirst().orElse(null);
		var permissions = authorities.stream().filter(a -> a.startsWith("PERM_")).map(a -> a.substring(5)).sorted().toList();
		var capabilities = new ArrayList<String>();
		if (!suspended) {
			capabilities.addAll(List.of(RESERVE, OWN_RESERVATIONS, EDIT_PROFILE, EDIT_PREFERENCES));
			if (staff) {
				capabilities.add(ADMINISTRATION);
			}
			if (mfaRequired) {
				capabilities.add(COMPLETE_STAFF_MFA);
			}
		}
		return new MeResponse(userId, jwt.getClaimAsString("email"), emailVerified(jwt), staff, mfaRequired, authorities.contains(StaffAuthoritiesConverter.MFA_RECOVERED), role, role == null ? List.of() : List.of(role), permissions,
				customer == null ? null : customer.id(), suspended ? "SUSPENDED" : "ACTIVE", profile(jwt, customer), Preferences.of(settings), List.copyOf(capabilities));
	}

	private Profile profile(Jwt jwt, Customer customer) {
		var meta = jwt.getClaim("user_metadata") instanceof Map<?, ?> m ? m : Map.of();
		var avatar = avatar(text(meta.get("avatar_url"), 2048), text(meta.get("picture"), 2048));
		if (customer != null) {
			return new Profile(clean(customer.firstName() + " " + customer.lastName(), 201), customer.firstName(), customer.lastName(), avatar, true);
		}
		var name = firstNonNull(text(meta.get("full_name"), 200), text(meta.get("name"), 200));
		return new Profile(name, null, null, avatar, false);
	}

	/** {@code https} on an allowed host, no credentials in the URL; anything else is no picture. */
	String avatar(String... candidates) {
		for (var raw : candidates) {
			if (raw == null) {
				continue;
			}
			try {
				var uri = URI.create(raw);
				var host = uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
				if ("https".equals(uri.getScheme()) && host != null && uri.getUserInfo() == null && uri.getPort() == -1 && avatarHosts.contains(host)) {
					return uri.toString();
				}
			} catch (IllegalArgumentException ignored) {
				// not a URL: no picture
			}
		}
		return null;
	}

	private static String text(Object value, int max) {
		return value instanceof String s ? clean(s, max) : null;
	}

	/** Control characters removed, whitespace collapsed, length capped; empty = null. */
	private static String clean(String s, int max) {
		var c = s.replaceAll("\\p{Cntrl}", " ").replaceAll("\\s+", " ").strip();
		if (c.isEmpty()) {
			return null;
		}
		return c.length() > max ? c.substring(0, max).strip() : c;
	}

	private static String firstNonNull(String a, String b) {
		return a != null ? a : b;
	}

	private static List<String> authorities(Authentication authentication) {
		return authentication.getAuthorities().stream().map(a -> a.getAuthority()).toList();
	}

	/** Informational only (never used for authorization): Supabase issues sessions to verified addresses when confirmation is enabled. */
	private static boolean emailVerified(Jwt jwt) {
		var top = jwt.getClaim("email_verified");
		if (top instanceof Boolean b) {
			return b;
		}
		var meta = jwt.getClaim("user_metadata");
		return meta instanceof Map<?, ?> m && Boolean.TRUE.equals(m.get("email_verified"));
	}
}
