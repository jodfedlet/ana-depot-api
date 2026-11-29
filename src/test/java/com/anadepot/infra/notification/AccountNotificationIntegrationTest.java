package com.anadepot.infra.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.anadepot.core.customer.model.AccountSettings;
import com.anadepot.core.customer.repository.AccountIdentityRepository;
import com.anadepot.core.customer.repository.AccountSettingsRepository;
import com.anadepot.core.notification.model.NotificationType;
import com.anadepot.infra.ApiTestSupport;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

/**
 * Automatic local user synchronization and the account e-mails it triggers, over the real PostgreSQL, the real security chain and the real dispatcher (only the mail transport is
 * scripted). Tokens are signed with a LOCAL key: this proves our behaviour, not Supabase's issuing of {@code app_metadata}.
 */
@Import(AccountNotificationIntegrationTest.ScriptedTransportConfig.class)
class AccountNotificationIntegrationTest extends ApiTestSupport {

	static final class Scripted implements MailTransport {
		final List<OutgoingMail> sent = new CopyOnWriteArrayList<>();
		volatile Function<OutgoingMail, MailFailure> failure = m -> null;

		@Override
		public boolean delivers() {
			return true;
		}

		@Override
		public void send(OutgoingMail mail) {
			var f = failure.apply(mail);
			if (f != null) {
				throw f;
			}
			sent.add(mail);
		}
	}

	@TestConfiguration
	static class ScriptedTransportConfig {
		@Bean
		@Primary
		Scripted accountScriptedTransport() {
			return new Scripted();
		}
	}

	@Autowired Scripted transport;
	@Autowired NotificationJpaRepository notifications;
	@Autowired NotificationDeliveryJpaRepository deliveries;
	@Autowired NotificationDispatcher dispatcher;
	@Autowired AccountIdentityRepository identities;
	@Autowired AccountSettingsRepository settings;

	@BeforeEach
	void reset() {
		transport.sent.clear();
		transport.failure = m -> null;
	}

	private static String signIn(UUID id, String email, Map<String, Object> extra) {
		var claims = new java.util.HashMap<String, Object>(extra);
		claims.put("email", email);
		return tokenIssuedAt(id, Instant.now().minusSeconds(5), Instant.now().plusSeconds(600), claims);
	}

	private List<NotificationType> typesOf(UUID id) {
		return notifications.findByAccountIdOrderByCreatedAt(id).stream().map(n -> NotificationType.valueOf(n.type)).toList();
	}

	// ---- user synchronization ---------------------------------------------------------------------------------

	@Test
	void aNewSupabaseUserGetsALocalAccountAndExactlyOneCustomerWelcomeNoMatterHowOftenTheySignIn() throws Exception {
		var id = UUID.randomUUID();
		var email = "nouvelle." + id + "@example.test";
		var token = signIn(id, email, Map.of("user_metadata", Map.of("full_name", "Marie  Dupont")));
		assertThat(identities.find(id)).isEmpty();
		for (int i = 0; i < 4; i++) {
			get("/api/v1/me", token).andExpect(status().isOk());
		}
		var account = identities.find(id).orElseThrow();
		assertThat(account.email()).isEqualTo(email);
		assertThat(account.displayName()).isEqualTo("Marie Dupont");
		assertThat(account.onboardedAt()).isNotNull();
		assertThat(settings.find(id).orElseThrow().suspended()).isFalse();
		assertThat(typesOf(id)).containsExactly(NotificationType.CUSTOMER_WELCOME);
		assertThat(staffDirectory.isActiveStaff(id)).isFalse();
	}

	@Test
	void anExistingLocalAccountIsReusedAndItsProfileFollowsTheProviderWithoutAnotherWelcome() throws Exception {
		var id = UUID.randomUUID();
		get("/api/v1/me", signIn(id, "avant." + id + "@example.test", Map.of())).andExpect(status().isOk());
		var before = identities.find(id).orElseThrow();
		// the person changes their address and name at the provider: the SAME account follows (found by user id, not by address)
		var changed = "apres." + id + "@example.test";
		get("/api/v1/me", signIn(id, changed, Map.of("user_metadata", Map.of("name", "Nouveau Nom")))).andExpect(status().isOk());
		var after = identities.find(id).orElseThrow();
		assertThat(after.userId()).isEqualTo(id);
		assertThat(after.email()).isEqualTo(changed);
		assertThat(after.displayName()).isEqualTo("Nouveau Nom");
		assertThat(after.onboardedAt()).isEqualTo(before.onboardedAt());
		assertThat(typesOf(id)).containsExactly(NotificationType.CUSTOMER_WELCOME);
	}

	@Test
	void anAddressTakenOverByAnotherUserNeverMergesOrDuplicatesAccounts() throws Exception {
		var first = UUID.randomUUID();
		var second = UUID.randomUUID();
		var shared = "partage." + first + "@example.test";
		get("/api/v1/me", signIn(first, shared, Map.of())).andExpect(status().isOk());
		get("/api/v1/me", signIn(second, shared, Map.of())).andExpect(status().isOk());
		assertThat(identities.find(first).orElseThrow().email()).isEqualTo(shared);
		assertThat(identities.find(second).orElseThrow().email()).isEqualTo(shared);
		assertThat(typesOf(first)).hasSize(1);
		assertThat(typesOf(second)).hasSize(1);
	}

	@Test
	void simultaneousFirstSignInsCreateOneAccountAndOneWelcome() throws Exception {
		var id = UUID.randomUUID();
		var token = signIn(id, "course." + id + "@example.test", Map.of());
		int threads = 8;
		var start = new CountDownLatch(1);
		var pool = Executors.newFixedThreadPool(threads);
		var failures = new CopyOnWriteArrayList<Throwable>();
		var futures = new ArrayList<java.util.concurrent.Future<?>>();
		for (int i = 0; i < threads; i++) {
			futures.add(pool.submit(() -> {
				try {
					start.await();
					get("/api/v1/me", token).andExpect(status().isOk());
				} catch (Throwable t) {
					failures.add(t);
				}
			}));
		}
		start.countDown();
		for (var f : futures) {
			f.get();
		}
		pool.shutdown();
		assertThat(failures).isEmpty();
		assertThat(identities.find(id)).isPresent();
		assertThat(typesOf(id)).containsExactly(NotificationType.CUSTOMER_WELCOME);
	}

	@Test
	void aPersonWhoseAddressIsNotVerifiedIsSynchronizedButWelcomedOnlyAfterVerifying() throws Exception {
		var id = UUID.randomUUID();
		var email = "verif." + id + "@example.test";
		get("/api/v1/me", signIn(id, email, Map.of("user_metadata", Map.of("email_verified", false)))).andExpect(status().isOk());
		assertThat(identities.find(id).orElseThrow().onboardedAt()).isNull();
		assertThat(typesOf(id)).isEmpty();
		get("/api/v1/me", signIn(id, email, Map.of("user_metadata", Map.of("email_verified", true)))).andExpect(status().isOk());
		get("/api/v1/me", signIn(id, email, Map.of("user_metadata", Map.of("email_verified", true)))).andExpect(status().isOk());
		assertThat(typesOf(id)).containsExactly(NotificationType.CUSTOMER_WELCOME);
	}

	@Test
	void theWelcomeMatchesTheRoleTheTrustedMetadataGrants() throws Exception {
		var admin = UUID.randomUUID();
		var manager = UUID.randomUUID();
		get("/api/v1/me", signIn(admin, admin + "@example.test", Map.of("app_metadata", Map.of("roles", List.of("admin"))))).andExpect(status().isOk());
		get("/api/v1/me", signIn(manager, manager + "@example.test", Map.of("app_metadata", Map.of("roles", List.of("manager"))))).andExpect(status().isOk());
		assertThat(typesOf(admin)).containsExactly(NotificationType.ADMIN_WELCOME);
		assertThat(typesOf(manager)).containsExactly(NotificationType.STAFF_WELCOME);
		assertThat(staffDirectory.isActiveStaff(admin)).isTrue();
	}

	// ---- delivery: language, variables, logs, retry, no duplicates -----------------------------------------------

	@Test
	void theWelcomeIsRenderedInThePreferredLanguageWithItsVariablesAndSentOnce() throws Exception {
		var id = UUID.randomUUID();
		settings.save(AccountSettings.defaults(id).withPreferences(null, "ht"));   // the person chose Haitian Creole before their first sign-in
		var email = "kreyol." + id + "@example.test";
		get("/api/v1/me", signIn(id, email, Map.of("user_metadata", Map.of("full_name", "Évelyne <b>X</b>")))).andExpect(status().isOk());
		for (int i = 0; i < 3; i++) {
			dispatcher.dispatchOnce(Instant.now());
		}
		var mine = transport.sent.stream().filter(m -> m.to().equals(email)).toList();
		assertThat(mine).hasSize(1);
		var mail = mine.get(0);
		assertThat(mail.subject()).startsWith("Byenvini");
		assertThat(mail.html()).contains("Bonjou Évelyne &lt;b&gt;X&lt;/b&gt;,").doesNotContain("<b>X</b>").doesNotContain("Bienvenue").contains("Ana Dépôt");
		assertThat(mail.text()).contains("Bonjou").doesNotContain("[(");
		var row = notifications.findByAccountIdOrderByCreatedAt(id).get(0);
		assertThat(row.status).isEqualTo("SENT");
		assertThat(deliveries.findByNotificationIdOrderByOccurredAtAsc(row.id)).extracting(d -> d.outcome).containsExactly("SENT");
	}

	@Test
	void withoutAPreferenceTheWelcomeFallsBackToFrenchAndTheStaffRoleIsShown() throws Exception {
		var id = UUID.randomUUID();
		var email = "equipe." + id + "@example.test";
		get("/api/v1/me", signIn(id, email, Map.of("app_metadata", Map.of("roles", List.of("staff"))))).andExpect(status().isOk());
		dispatcher.dispatchOnce(Instant.now());
		var mail = transport.sent.stream().filter(m -> m.to().equals(email)).findFirst().orElseThrow();
		assertThat(mail.subject()).startsWith("Bienvenue dans l’équipe");
		assertThat(mail.html()).contains("Équipe", "Votre rôle");
	}

	@Test
	void aTemporaryFailureIsLoggedAndRetriedThenSucceedsAndAPermanentOneIsDeadAndLogged() throws Exception {
		var id = UUID.randomUUID();
		var email = "retry." + id + "@example.test";
		get("/api/v1/me", signIn(id, email, Map.of())).andExpect(status().isOk());
		transport.failure = m -> m.to().equals(email) ? new MailFailure("smtp_unavailable", false, null) : null;
		var t0 = Instant.now();
		dispatcher.dispatchOnce(t0);
		var row = notifications.findByAccountIdOrderByCreatedAt(id).get(0);
		assertThat(notifications.findById(row.id).orElseThrow().status).isEqualTo("RETRY");
		transport.failure = m -> null;
		dispatcher.dispatchOnce(t0.plus(Duration.ofHours(7)));
		var after = notifications.findById(row.id).orElseThrow();
		assertThat(after.status).isIn("SENT", "CAPTURED");
		assertThat(deliveries.findByNotificationIdOrderByOccurredAtAsc(row.id)).extracting(d -> d.outcome + ":" + d.errorCode).containsExactly("RETRY:smtp_unavailable", "SENT:null");

		var bad = UUID.randomUUID();
		var badEmail = "dead." + bad + "@example.test";
		get("/api/v1/me", signIn(bad, badEmail, Map.of())).andExpect(status().isOk());
		transport.failure = m -> m.to().equals(badEmail) ? new MailFailure("recipient_rejected", true, null) : null;
		dispatcher.dispatchOnce(Instant.now());
		var dead = notifications.findByAccountIdOrderByCreatedAt(bad).get(0);
		assertThat(notifications.findById(dead.id).orElseThrow().status).isEqualTo("DEAD");
		assertThat(deliveries.findByNotificationIdOrderByOccurredAtAsc(dead.id)).extracting(d -> d.outcome + ":" + d.errorCode).containsExactly("DEAD:recipient_rejected");
	}

	@Test
	void aStaffWelcomeIsNotSentAfterTheRoleWasWithdrawn() throws Exception {
		var id = UUID.randomUUID();
		var email = "retire." + id + "@example.test";
		get("/api/v1/me", signIn(id, email, Map.of("app_metadata", Map.of("roles", List.of("manager"))))).andExpect(status().isOk());
		staffDirectory.deactivate(id);   // the role was withdrawn before the message went out
		dispatcher.dispatchOnce(Instant.now());
		assertThat(transport.sent.stream().filter(m -> m.to().equals(email))).isEmpty();
		assertThat(notifications.findByAccountIdOrderByCreatedAt(id).get(0).status).isEqualTo("SUPERSEDED");
	}
}
