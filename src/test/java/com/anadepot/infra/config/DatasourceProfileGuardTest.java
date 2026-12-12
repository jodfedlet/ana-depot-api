package com.anadepot.infra.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/**
 * SEC-009 regression: a shared (non-loopback) database never runs with the local defaults (staff MFA off, mail only logged, HSTS off, no production guard).
 * The audit missed that this guard existed; it is now tested, and "local" means the HOST is loopback, not that "localhost" appears somewhere in the URL.
 */
class DatasourceProfileGuardTest {

	private static void start(String url, String... profiles) {
		var env = new MockEnvironment().withProperty("spring.datasource.url", url);
		env.setActiveProfiles(profiles);
		new DatasourceProfileGuard(env).check();
	}

	@Test
	void aSharedDatabaseWithoutTheDevOrProdProfileIsRefused() {
		assertThatThrownBy(() -> start("jdbc:postgresql://db.example:5432/postgres")).hasMessageContaining("neither dev nor prod");
		assertThatThrownBy(() -> start("jdbc:postgresql://db.example:5432/postgres", "local")).hasMessageContaining("neither dev nor prod");
		assertThatCode(() -> start("jdbc:postgresql://db.example:5432/postgres?sslmode=require", "prod")).doesNotThrowAnyException();
		assertThatCode(() -> start("jdbc:postgresql://db.example:5432/postgres", "dev")).doesNotThrowAnyException();
	}

	@Test
	void aLocalDatabaseNeedsNoProfile() {
		assertThatCode(() -> start("jdbc:postgresql://localhost:5432/ana_depot")).doesNotThrowAnyException();
		assertThatCode(() -> start("jdbc:postgresql://127.0.0.1/ana_depot", "local")).doesNotThrowAnyException();
		assertThatCode(() -> start("jdbc:postgresql://[::1]:5432/ana_depot")).doesNotThrowAnyException();
	}

	@Test
	void localhostSomewhereElseInTheUrlIsNotLocal() {
		assertThat(DatasourceProfileGuard.local("jdbc:postgresql://localhost.db.example:5432/postgres")).isFalse();
		assertThat(DatasourceProfileGuard.local("jdbc:postgresql://db.example:5432/postgres?ApplicationName=localhost")).isFalse();
		assertThat(DatasourceProfileGuard.local("jdbc:postgresql://user:127.0.0.1@db.example/postgres")).isFalse();
		assertThat(DatasourceProfileGuard.local("jdbc:postgresql://localhost:5432,db.example:5432/postgres")).isFalse();
		assertThat(DatasourceProfileGuard.local("jdbc:postgresql://localhost:5432,127.0.0.1:5433/postgres")).isTrue();
	}

	@Test
	void aHostedProfileWithoutAUrlIsRefused() {
		assertThatThrownBy(() -> start("", "prod")).hasMessageContaining("SPRING_DATASOURCE_URL");
	}
}
