package com.anadepot.infra.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.core.shared.AuditRecorder;
import com.anadepot.core.shared.TransactionBoundary;
import com.anadepot.core.staff.model.StaffRole;
import com.anadepot.infra.ApiTestSupport;
import com.anadepot.infra.config.AnaProperties;
import java.util.UUID;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * "Store Owner Setup" against real PostgreSQL and the real security chain (tokens signed with a local test key, NOT Supabase): the first administrator is provisioned from
 * ANA_BOOTSTRAP_ADMIN_SUBJECT exactly once, and the setting does nothing afterwards. The test starts from an EMPTY staff table INSIDE a transaction that is rolled back, so the
 * other test classes (which share this database) never see it.
 */
class StaffBootstrapIntegrationTest extends ApiTestSupport {

	@Autowired private PlatformTransactionManager transactions;
	@Autowired private StaffMemberJpaRepository members;
	@Autowired private EntityManager entityManager;
	@Autowired private AuditRecorder audit;
	@Autowired private TransactionBoundary boundary;

	private StaffBootstrap bootstrap(String subject) {
		var props = new AnaProperties(null, null, null, new AnaProperties.Security(null, null, null, "authenticated", subject), null, null, null);
		return new StaffBootstrap(staffDirectory, props, audit, boundary);
	}

	private void start(String subject) {
		bootstrap(subject).run(new DefaultApplicationArguments());
	}

	@Test
	void theFirstAdministratorIsProvisionedOnceThenBootstrapIsOffForever() {
		new TransactionTemplate(transactions).executeWithoutResult(tx -> {
			try {
				members.deleteAll();
				entityManager.flush();
				var owner = UUID.randomUUID();
				var customer = UUID.randomUUID();
				var intruder = UUID.randomUUID();

				// a fresh store: an ordinary customer account is not staff, the administration answers 403 (deny by default), a start with no setting grants nothing
				assertThat(staffDirectory.hasAnyStaff()).isFalse();
				start(null);
				start("   ");
				start("owner@example.com");     // an e-mail address is not an identity
				assertThat(staffDirectory.hasAnyStaff()).isFalse();
				get("/api/v1/me", token(owner)).andExpect(status().isOk()).andExpect(jsonPath("$.staff").value(false));
				get("/api/v1/admin/reservations", token(owner)).andExpect(status().isForbidden());

				// first start with the owner's Supabase user id
				start(owner.toString());
				assertThat(staffDirectory.activeRole(owner)).contains(StaffRole.OWNER);
				get("/api/v1/me", token(owner)).andExpect(jsonPath("$.staff").value(true)).andExpect(jsonPath("$.role").value("OWNER"));
				get("/api/v1/admin/reservations", token(owner)).andExpect(status().isOk());
				entityManager.flush();   // JPA writes lazily; the JDBC query below must see the audit row
				assertThat(entityManager.createQuery("select count(a) from AuditEventEntity a where a.action = 'STAFF_BOOTSTRAPPED' and a.targetId = :id", Long.class).setParameter("id", owner.toString()).getSingleResult()).isEqualTo(1L);

				// a customer who signed up normally gets nothing from it
				get("/api/v1/admin/reservations", token(customer)).andExpect(status().isForbidden());

				// later starts: the setting is ignored, whoever it names (a stale or tampered value cannot re-grant) ...
				start(intruder.toString());
				start(owner.toString());
				assertThat(staffDirectory.isActiveStaff(intruder)).isFalse();
				get("/api/v1/admin/reservations", token(intruder)).andExpect(status().isForbidden());

				// ... even when every member has been switched off: only a deliberate database operation can reopen it
				staffDirectory.deactivate(owner);
				start(intruder.toString());
				assertThat(staffDirectory.isActiveStaff(intruder)).isFalse();
				assertThat(members.count()).isEqualTo(1L);
				get("/api/v1/admin/reservations", token(owner)).andExpect(status().isForbidden());   // deactivation is immediate
			} catch (Exception e) {
				throw new IllegalStateException(e);
			} finally {
				tx.setRollbackOnly();
			}
		});
	}
}
