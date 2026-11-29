package com.anadepot.infra.security;

import com.anadepot.core.customer.model.AccountStatus;
import com.anadepot.core.customer.repository.AccountSettingsRepository;
import com.anadepot.core.staff.model.Permission;
import com.anadepot.core.staff.service.StaffRecoveryService;
import java.util.ArrayList;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Turns a VERIFIED token into the application's authentication: identity comes from the token ({@code sub}), what the
 * person may do comes from OUR database. A suspended account ({@code user_accounts}) gets {@link #ACCOUNT_SUSPENDED} and nothing else. Everyone with a valid token gets {@code AUTHENTICATED}; an active staff member also gets {@code STAFF}, {@code STAFF_ROLE_<role>} and one {@code PERM_<permission>} per
 * permission of their role (D14). Claims such as {@code role} or {@code user_metadata} are ignored; the ONE trusted exception is {@code app_metadata.roles}, which {@link AuthenticatedUserSynchronizer} applies to the staff table (always, no switch) BEFORE the lookup below, so the table stays the only thing consulted here.
 *
 * With {@code ana.staff.require-mfa} an active staff member whose session has not completed a second factor ({@code aal} is not {@code aal2}; the claim is part of the signed token, not
 * user-editable metadata) gets {@code MFA_REQUIRED} instead of {@code STAFF}: they can sign in, enroll, verify or redeem a recovery code, and nothing else. A session that redeemed a recovery code
 * (D15) is treated as having passed the requirement and carries {@code MFA_RECOVERED} until the code's time runs out.
 */
@Component
public class StaffAuthoritiesConverter implements Converter<Jwt, AbstractAuthenticationToken> {

	public static final String AUTHENTICATED = "AUTHENTICATED";
	public static final String STAFF = "STAFF";
	public static final String MFA_REQUIRED = "MFA_REQUIRED";
	/** The session passed the second-factor requirement through a recovery code, not through an authenticator. */
	public static final String MFA_RECOVERED = "MFA_RECOVERED";
	public static final String ROLE_PREFIX = "STAFF_ROLE_";
	/**
	 * The store suspended this account ({@code user_accounts.status}). It REPLACES every other authority: no {@code AUTHENTICATED}, no staff role, so every account and admin
	 * endpoint refuses it by default; only {@code GET /api/v1/me} answers (with the status, so the interface can say why).
	 */
	public static final String ACCOUNT_SUSPENDED = "ACCOUNT_SUSPENDED";

	/** The authority that carries one {@link Permission}; the HTTP rules ({@code AdminAccessRules}) require exactly these. */
	public static String permission(Permission p) {
		return "PERM_" + p.name();
	}

	private final StaffDirectory staff;
	private final StaffProperties properties;
	private final StaffRecoveryService recovery;
	private final AccountSettingsRepository accounts;
	private final AuthenticatedUserSynchronizer synchronizer;

	StaffAuthoritiesConverter(StaffDirectory staff, StaffProperties properties, StaffRecoveryService recovery, AccountSettingsRepository accounts, AuthenticatedUserSynchronizer synchronizer) {
		this.synchronizer = synchronizer;
		this.staff = staff;
		this.accounts = accounts;
		this.properties = properties;
		this.recovery = recovery;
	}

	@Override
	public AbstractAuthenticationToken convert(Jwt jwt) {
		var authorities = new ArrayList<SimpleGrantedAuthority>();
		if (accounts.status(UUID.fromString(jwt.getSubject())) == AccountStatus.SUSPENDED) {
			authorities.add(new SimpleGrantedAuthority(ACCOUNT_SUSPENDED));
			return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
		}
		authorities.add(new SimpleGrantedAuthority(AUTHENTICATED));
		synchronizer.synchronize(jwt);   // only a verified token of an account that is not suspended reaches this point: account, address and trusted role are brought in line BEFORE the lookup below
		staff.activeRole(UUID.fromString(jwt.getSubject())).ifPresent(role -> {
			if (properties.requireMfa() && !"aal2".equals(jwt.getClaimAsString("aal"))) {
				// no second factor in this session: only a recovery code redeemed by THIS session (and still within its time) stands in for it
				if (!recovery.isRecoveredSession(UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("session_id"))) {
					authorities.add(new SimpleGrantedAuthority(MFA_REQUIRED));
					return;
				}
				authorities.add(new SimpleGrantedAuthority(MFA_RECOVERED));
			}
			authorities.add(new SimpleGrantedAuthority(STAFF));
			authorities.add(new SimpleGrantedAuthority(ROLE_PREFIX + role.name()));
			role.permissions().forEach(p -> authorities.add(new SimpleGrantedAuthority(permission(p))));
		});
		return new JwtAuthenticationToken(jwt, authorities, jwt.getSubject());
	}
}
