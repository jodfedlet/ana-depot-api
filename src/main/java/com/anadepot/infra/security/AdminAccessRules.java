package com.anadepot.infra.security;

import com.anadepot.core.staff.model.Permission;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer;

/**
 * THE table that says which {@link Permission} each staff endpoint needs (D14). Order matters: the first matching rule wins, so specific paths come before general ones.
 * Anything under {@code /api/v1/admin} that is not listed needs the OWNER role: a new endpoint is closed to Managers and counter staff until someone decides otherwise.
 * {@code AdminAccessMatrixIntegrationTest} walks every mapped admin handler and fails if one is not covered by an explicit rule below.
 */
final class AdminAccessRules {

	private static final String A = "/api/v1/admin";

	private AdminAccessRules() {
	}

	static void apply(AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry a) {
		// payments of ONE reservation (counter work) and the money corrections (Owner, Manager)
		a.requestMatchers(HttpMethod.POST, A + "/reservations/*/payments").hasAuthority(perm(Permission.PAYMENTS_RECORD));
		a.requestMatchers(HttpMethod.GET, A + "/reservations/*/payments", A + "/reservations/*/ledger", A + "/reservations/*/reconciliation").hasAuthority(perm(Permission.PAYMENTS_RECORD));
		a.requestMatchers(HttpMethod.GET, A + "/payment-attempts").hasAuthority(perm(Permission.PAYMENTS_RECORD));
		a.requestMatchers(HttpMethod.POST, A + "/reservations/*/payment-adjustments", A + "/payments/*/reversal").hasAuthority(perm(Permission.PAYMENTS_CORRECT));
		a.requestMatchers(HttpMethod.GET, A + "/payments", A + "/payments/*").hasAuthority(perm(Permission.REPORTS_VIEW));

		// MonCash / NatCash verification (Owner, Manager): the queue, the receipt and every decision. A counter-staff member can neither see receipts nor decide.
		a.requestMatchers(A + "/manual-payments", A + "/manual-payments/**").hasAuthority(perm(Permission.PAYMENTS_VERIFY));
		// the team's in-app notifications: any active member; WHICH alerts they get is filtered by their permissions in the controller
		a.requestMatchers(A + "/alerts", A + "/alerts/**").hasAuthority(StaffAuthoritiesConverter.STAFF);

		// the member's own recovery codes: any active team member (including a session that got in with a recovery code, who must make a new set)
		a.requestMatchers(A + "/me/**").hasAuthority(StaffAuthoritiesConverter.STAFF);

		a.requestMatchers(A + "/reservations/**").hasAuthority(perm(Permission.RESERVATIONS));

		a.requestMatchers(HttpMethod.GET, A + "/inventory", A + "/inventory/**").hasAuthority(perm(Permission.INVENTORY_VIEW));
		a.requestMatchers(A + "/inventory", A + "/inventory/**").hasAuthority(perm(Permission.INVENTORY_ADJUST));

		a.requestMatchers(A + "/products", A + "/products/**", A + "/categories", A + "/categories/**", A + "/catalog/**").hasAuthority(perm(Permission.CATALOG_MANAGE));

		a.requestMatchers(HttpMethod.GET, A + "/customers", A + "/customers/**").hasAuthority(perm(Permission.CUSTOMERS_VIEW));
		// suspending or reactivating a customer's sign-in account (locks a person out): owner only. Listed before the general customer update so it is not swallowed by it.
		a.requestMatchers(HttpMethod.PUT, A + "/customers/*/account-status").hasAuthority(perm(Permission.SECURITY_MANAGE));
		a.requestMatchers(HttpMethod.PUT, A + "/customers/*").hasAuthority(perm(Permission.CUSTOMERS_EDIT));

		a.requestMatchers(HttpMethod.GET, A + "/reports/**").hasAuthority(perm(Permission.REPORTS_VIEW));

		a.requestMatchers(HttpMethod.GET, A + "/notifications", A + "/notifications/**").hasAuthority(perm(Permission.NOTIFICATIONS_VIEW));
		a.requestMatchers(HttpMethod.POST, A + "/notifications/*/retry").hasAuthority(perm(Permission.NOTIFICATIONS_RESEND));

		// delivery zones: whoever handles orders may read them (fees, coverage); only the people who set up the store change them
		a.requestMatchers(HttpMethod.GET, A + "/delivery/**").hasAuthority(perm(Permission.RESERVATIONS));
		a.requestMatchers(A + "/delivery/**").hasAuthority(perm(Permission.SETTINGS_MANAGE));

		a.requestMatchers(A + "/settings/**").hasAuthority(perm(Permission.SETTINGS_MANAGE));
		a.requestMatchers(A + "/staff", A + "/staff/**").hasAuthority(perm(Permission.TEAM_MANAGE));

		// closed by default: an endpoint nobody listed is for the owner only
		a.requestMatchers(A + "/**").hasAuthority(StaffAuthoritiesConverter.ROLE_PREFIX + "OWNER");
	}

	private static String perm(Permission p) {
		return StaffAuthoritiesConverter.permission(p);
	}
}
