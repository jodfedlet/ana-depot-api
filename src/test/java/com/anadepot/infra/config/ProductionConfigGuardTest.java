package com.anadepot.infra.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.junit.jupiter.api.Test;

class ProductionConfigGuardTest {

	private static AnaProperties props(String supabaseUrl, String issuer, List<String> proxies) {
		return new AnaProperties(null, null, new AnaProperties.RateLimit(true, proxies, null, null, null, false, null),
				new AnaProperties.Security(supabaseUrl, issuer, null, "authenticated"), null, null, null);
	}

	@Test
	void aCompleteConfigurationHasNoProblems() {
		assertThat(ProductionConfigGuard.problems("jdbc:postgresql://db.example:5432/postgres?sslmode=require", "ana", "secret", props(null, "https://x.supabase.co/auth/v1", List.of("10.0.0.0/8")))).isEmpty();
		assertThat(ProductionConfigGuard.problems("jdbc:postgresql://db.example:5432/postgres", "ana", "secret", props("https://x.supabase.co", null, List.of()))).isEmpty();
	}

	@Test
	void everyMissingPieceIsNamedAndNoValueIsEverIncluded() {
		var problems = ProductionConfigGuard.problems(null, "", null, props(null, null, null));
		assertThat(problems).hasSize(4);
		assertThat(String.join(" ", problems)).contains("SPRING_DATASOURCE_URL", "SPRING_DATASOURCE_USERNAME", "SPRING_DATASOURCE_PASSWORD", "SUPABASE_JWT_ISSUER");
	}

	@Test
	void aHalfConfiguredR2IsAProblemButNoR2AtAllIsOnlyAWarning() {
		var half = new AnaProperties(null, null, new AnaProperties.RateLimit(true, List.of("10.0.0.1"), null, null, null, false, null), new AnaProperties.Security(null, "https://x/auth/v1", null, "authenticated"), null,
				new AnaProperties.Storage(new AnaProperties.R2("acct", "bucket", null, null, null, null, true)), null);
		var problems = ProductionConfigGuard.problems("jdbc:postgresql://h/db", "a", "b", half);
		assertThat(problems).singleElement().asString().contains("R2_ACCESS_KEY_ID", "R2_SECRET_ACCESS_KEY", "R2_PUBLIC_BASE_URL").doesNotContain("acct");
		assertThat(ProductionConfigGuard.warnings("jdbc:postgresql://h:5432/db?sslmode=require", props(null, "https://x/auth/v1", List.of("10.0.0.1")))).singleElement().asString().contains("R2 is not configured");
	}

	@Test
	void aNonPostgresUrlIsRefused() {
		assertThat(ProductionConfigGuard.problems("jdbc:mysql://x/db", "a", "b", props(null, "https://x/auth/v1", null))).singleElement().asString().contains("jdbc:postgresql");
	}

	@Test
	void warningsPointAtTlsThePoolerAndProxies() {
		var warnings = ProductionConfigGuard.warnings("jdbc:postgresql://pooler.example:6543/postgres", props(null, "https://x/auth/v1", List.of()));
		assertThat(warnings).hasSize(4);
		assertThat(ProductionConfigGuard.warnings("jdbc:postgresql://h:5432/postgres?sslmode=require", props(null, "https://x/auth/v1", List.of("10.0.0.1")))).singleElement().asString().contains("R2");
		assertThat(ProductionConfigGuard.warnings("jdbc:postgresql://h:6543/postgres?sslmode=require&prepareThreshold=0", props(null, "https://x/auth/v1", List.of("10.0.0.1")))).singleElement().asString().contains("R2");
	}
	@Test
	void warningsNameNoHostingProviderAndRecogniseEveryCommonPoolerPort() {
		var noTls = ProductionConfigGuard.warnings("jdbc:postgresql://h:5432/db", props(null, "https://x/auth/v1", List.of("10.0.0.1")));
		assertThat(noTls).anySatisfy(w -> assertThat(w).contains("sslmode", "verify-full").doesNotContainIgnoringCase("supabase"));
		for (var port : List.of("6543", "6432")) {
			var pooled = ProductionConfigGuard.warnings("jdbc:postgresql://h:" + port + "/db?sslmode=require", props(null, "https://x/auth/v1", List.of("10.0.0.1")));
			assertThat(pooled).anySatisfy(w -> assertThat(w).contains("prepareThreshold=0", "docs/database-providers.md").doesNotContainIgnoringCase("supabase"));
		}
	}

	@Test
	void aFlywayRoleThatDiffersFromTheApplicationRoleIsWarnedAboutBecauseOfRowLevelSecurity() {
		assertThat(ProductionConfigGuard.roleWarnings("ana_app", null)).isEmpty();
		assertThat(ProductionConfigGuard.roleWarnings("ana_app", "")).isEmpty();
		assertThat(ProductionConfigGuard.roleWarnings("ana_app", "ana_app")).isEmpty();
		assertThat(ProductionConfigGuard.roleWarnings("ana_app", "ana_migrator")).singleElement().asString()
				.contains("OWN the tables", "BYPASSRLS").doesNotContain("ana_app", "ana_migrator");   // names a rule, never a credential or role name
	}

	// SEC-004: the proxy posture must be explicit and every trusted entry must be a real, bounded address.
	@Test
	void behindProxyMustBeTrueOrFalseWhenSet() {
		var none = new AnaProperties.RateLimit(true, List.of(), null, null, null, false, null);
		assertThat(ProductionConfigGuard.proxyProblems(null, none)).as("unset: logged as an error at start-up, not fatal").isEmpty();
		assertThat(ProductionConfigGuard.proxyProblems("yes", none)).singleElement().asString().contains("ANA_BEHIND_PROXY");
		assertThat(ProductionConfigGuard.proxyProblems("false", none)).isEmpty();
		assertThat(ProductionConfigGuard.proxyProblems(" TRUE ", new AnaProperties.RateLimit(true, List.of("10.0.0.0/8", "2001:db8::1"), null, null, null, true, null))).isEmpty();
	}

	@Test
	void aMalformedOrCatchAllTrustedProxyIsRefusedWithoutEchoingIt() {
		var bad = ProductionConfigGuard.proxyProblems("true", new AnaProperties.RateLimit(true, List.of("not-an-ip"), null, null, null, true, null));
		assertThat(bad).singleElement().asString().contains("ANA_RATE_LIMIT_TRUSTED_PROXIES").doesNotContain("not-an-ip");
		assertThat(ProductionConfigGuard.proxyProblems("true", new AnaProperties.RateLimit(true, List.of("0.0.0.0/0"), null, null, null, true, null))).singleElement().asString().contains("/0");
		assertThat(ProductionConfigGuard.proxyProblems("true", new AnaProperties.RateLimit(true, List.of("::/0"), null, null, null, true, null))).singleElement().asString().contains("/0");
	}

	@Test
	void aBehindProxyDeploymentWithNoTrustedProxyIsStillRefused() {
		assertThat(ProductionConfigGuard.problems("jdbc:postgresql://h/db", "a", "b",
				new AnaProperties(null, null, new AnaProperties.RateLimit(true, List.of(" ", ""), null, null, null, true, null), new AnaProperties.Security(null, "https://x/auth/v1", null, "authenticated"), null, null, null)))
				.anySatisfy(p -> assertThat(p).contains("ANA_RATE_LIMIT_TRUSTED_PROXIES"));
	}

	@Test
	void theTrustedProxyEnvironmentValueBindsToACleanList() {
		// application.yaml: trusted-proxies: ${ANA_RATE_LIMIT_TRUSTED_PROXIES:} — before SEC-004 the list was hard-coded to [] and this variable was ignored.
		var binder = new Binder(new MapConfigurationPropertySource(Map.of("ana.rate-limit.trusted-proxies", " 10.0.0.1, 10.1.0.0/16 ,")));
		assertThat(binder.bind("ana.rate-limit", AnaProperties.RateLimit.class).get().trustedProxies()).containsExactly("10.0.0.1", "10.1.0.0/16");
		var empty = new Binder(new MapConfigurationPropertySource(Map.of("ana.rate-limit.trusted-proxies", "", "ana.rate-limit.enabled", "true")));
		assertThat(empty.bind("ana.rate-limit", AnaProperties.RateLimit.class).get().trustedProxies()).isEmpty();
	}
}
