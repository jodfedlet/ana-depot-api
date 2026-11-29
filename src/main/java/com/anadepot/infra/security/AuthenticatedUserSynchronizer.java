package com.anadepot.infra.security;

import com.anadepot.core.customer.model.IdentityClaims;
import com.anadepot.core.customer.service.UserSynchronizer;
import jakarta.annotation.PostConstruct;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Synchronization on every authenticated request. Only a token that was VERIFIED (signature, issuer, audience, expiry, subject) reaches this class. It lifts three things out of it and
 * hands them to {@link UserSynchronizer}: the immutable user id ({@code sub}), the address and name (display data), and the staff role of the TRUSTED {@code app_metadata.roles}
 * ({@link IdentityRoles}). {@code user_metadata} is read for the display name only, never for a role; nothing the browser sends besides the token is looked at.
 *
 * It is not optional. A role granted at the provider is applied at the person's next request; a role removed is withdrawn as soon as their token carries the new list (or at once, by
 * the webhook). A token issued before the newest decision applied to a member can never undo it (see {@code IdentityAccessSync}). A failure never breaks the request and never grants
 * anything: the person keeps what OUR tables say until the next successful synchronization.
 */
@Component
public class AuthenticatedUserSynchronizer {

	private static final Logger log = LoggerFactory.getLogger(AuthenticatedUserSynchronizer.class);

	private final UserSynchronizer users;
	private final IdentitySyncProperties properties;

	AuthenticatedUserSynchronizer(UserSynchronizer users, IdentitySyncProperties properties) {
		this.users = users;
		this.properties = properties;
	}

	@PostConstruct
	void announce() {
		log.info("User and role synchronization with the sign-in provider is active (app_metadata.roles of verified tokens{}).", properties.webhookConfigured() ? " and the webhook" : "");
		if (!properties.webhookConfigured()) {
			log.warn("ANA_IDENTITY_SYNC_WEBHOOK_SECRET is empty or shorter than {} characters: the webhook endpoint is OFF. Role changes are then applied the next time the person's token refreshes (up to one token lifetime), and a removed role of a person who is not signed in is not applied until they are.", IdentitySyncProperties.MIN_SECRET_LENGTH);
		}
	}

	public void synchronize(Jwt jwt) {
		UUID userId;
		try {
			userId = UUID.fromString(jwt.getSubject());
		} catch (IllegalArgumentException | NullPointerException e) {
			return;
		}
		try {
			var role = IdentityRoles.fromAppMetadata(jwt.getClaim(IdentityRoles.CLAIM)).orElse(null);
			var meta = jwt.getClaim("user_metadata") instanceof Map<?, ?> m ? m : Map.of();
			var name = meta.get("full_name") instanceof String s ? s : meta.get("name") instanceof String n ? n : null;
			// a person whose address the provider says is NOT verified is synchronized but welcomed after they verify it
			var welcome = !Boolean.FALSE.equals(meta.get("email_verified"));
			users.synchronize(new IdentityClaims(userId, jwt.getClaimAsString("email"), name, role, jwt.getIssuedAt(), welcome));
		} catch (RuntimeException e) {
			// without personal data: the user id and the kind of failure
			log.warn("Synchronizing user {} failed: {}", userId, e.getClass().getSimpleName());
		}
	}
}
