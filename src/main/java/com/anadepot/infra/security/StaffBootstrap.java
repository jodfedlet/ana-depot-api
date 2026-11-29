package com.anadepot.infra.security;

import com.anadepot.core.shared.Actor;
import com.anadepot.core.shared.AuditEvent;
import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.TransactionBoundary;
import com.anadepot.infra.config.AnaProperties;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Provisions the FIRST store administrator (docs/auth.md). If {@code ana.security.bootstrap-admin-subject} holds the
 * Supabase user id (UUID) of a person who already registered through normal sign-up AND the staff table is empty,
 * that person becomes staff. No credentials are involved, nothing is hardcoded, and the property is ignored once any
 * staff member exists (so a stale value cannot re-grant access).
 */
@Component
class StaffBootstrap implements ApplicationRunner {

	private static final Logger log = LoggerFactory.getLogger(StaffBootstrap.class);

	private final StaffDirectory staff;
	private final AnaProperties properties;
	private final AuditRecorder audit;
	private final TransactionBoundary tx;

	StaffBootstrap(StaffDirectory staff, AnaProperties properties, AuditRecorder audit, TransactionBoundary tx) {
		this.staff = staff;
		this.properties = properties;
		this.audit = audit;
		this.tx = tx;
	}

	@Override
	public void run(ApplicationArguments args) {
		var subject = properties.security().bootstrapAdminSubject();
		var configured = subject != null && !subject.isBlank();
		if (staff.hasAnyStaff()) {
			// Bootstrap is switched off by the first team member's existence, not by anybody remembering to remove the variable.
			if (configured) {
				log.info("ANA_BOOTSTRAP_ADMIN_SUBJECT is set but IGNORED: the store already has team members, so nobody is provisioned from configuration any more. The variable can be removed.");
			}
			return;
		}
		if (!configured) {
			log.warn("The store has NO administrator yet and ANA_BOOTSTRAP_ADMIN_SUBJECT is not set: the administration cannot be opened by anyone. Provision the first administrator (docs/auth.md, \"Store Owner Setup\").");
			return;
		}
		UUID userId;
		try {
			userId = UUID.fromString(subject.strip());
		} catch (IllegalArgumentException e) {
			log.error("ANA_BOOTSTRAP_ADMIN_SUBJECT is not a user id (a UUID such as 3f1c2a52-8d2e-4a43-9f0e-5b2f6c1d7a10: Supabase dashboard > Authentication > Users > User UID); no administrator was provisioned");
			return;
		}
		tx.inTransaction(() -> {
			staff.grant(userId, null, "bootstrap administrator");
			audit.record(AuditEvent.of("STAFF_BOOTSTRAPPED", "staff_member", userId, Actor.system(), Map.of(), Map.of("active", true), "initial administrator provisioning"));
		});
		log.info("Initial store administrator provisioned from configuration (user id {}). From now on this setting is ignored; it can be removed.", userId);
	}
}
