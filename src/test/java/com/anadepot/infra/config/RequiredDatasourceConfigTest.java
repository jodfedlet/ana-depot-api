package com.anadepot.infra.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.infra.AnaDepotApplication;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.mock.env.MockEnvironment;
import org.testcontainers.postgresql.PostgreSQLContainer;

class RequiredDatasourceConfigTest {

	private final RequiredDatasourceConfig check = new RequiredDatasourceConfig();

	@Test
	void everyMissingOrBlankVariableIsNamed() {
		var env = new MockEnvironment().withProperty("spring.datasource.url", "jdbc:postgresql://h/db").withProperty("spring.datasource.password", " ");
		assertThatThrownBy(() -> check.postProcessEnvironment(env, null)).isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("SPRING_DATASOURCE_USERNAME, SPRING_DATASOURCE_PASSWORD").hasMessageNotContaining("SPRING_DATASOURCE_URL");
	}

	@Test
	void aCompleteConfigurationPasses_andTheTestProfileIsLeftToItsOwnDatasource() {
		var complete = new MockEnvironment().withProperty("spring.datasource.url", "jdbc:postgresql://h/db")
				.withProperty("spring.datasource.username", "u").withProperty("spring.datasource.password", "p");
		assertThatCode(() -> check.postProcessEnvironment(complete, null)).doesNotThrowAnyException();
		var test = new MockEnvironment();
		test.setActiveProfiles("test");
		assertThatCode(() -> check.postProcessEnvironment(test, null)).doesNotThrowAnyException();
		assertThat(check.getOrder()).isEqualTo(org.springframework.core.Ordered.LOWEST_PRECEDENCE);
	}

	private static final String ISSUER_MISSING = "Required configuration is missing: SUPABASE_JWT_ISSUER or SUPABASE_URL";
	private static final String[] NO_ISSUER = {"--ana.security.jwt-issuer=", "--ana.security.supabase-url="};

	@ParameterizedTest
	@ValueSource(strings = {"dev", "prod"})
	void bothAuthenticationIssuerVariablesMissing_failsBeforeTheDatasourceOrFlywayAreTouched(String profile) {
		// the database is unreachable: had start-up got as far as the datasource or Flyway, the failure would be a connection error instead
		assertThatThrownBy(() -> start(profile, "jdbc:postgresql://127.0.0.1:1/none", "u", "p", NO_ISSUER))
				.satisfies(e -> assertThat(NestedExceptionUtils.getMostSpecificCause(e).getMessage()).isEqualTo(ISSUER_MISSING));
	}

	@ParameterizedTest
	@ValueSource(strings = {"dev", "prod"})
	void eitherAuthenticationIssuerVariableAloneIsEnoughToStart(String profile) {
		try (var postgres = new PostgreSQLContainer("postgres:17-alpine")) {
			postgres.start();
			for (var issuer : new String[][] {{"--ana.security.jwt-issuer=https://x.example/auth/v1", "--ana.security.supabase-url="},
					{"--ana.security.jwt-issuer=", "--ana.security.supabase-url=https://x.example"}}) {
				try (var context = start(profile, postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword(), issuer)) {
					assertThat(context.isRunning()).isTrue();
				}
			}
		}
	}

	private static ConfigurableApplicationContext start(String profile, String url, String user, String password, String... issuer) {
		var args = Stream.concat(Stream.of("--spring.profiles.active=" + profile, "--server.port=0", "--ana.mail.mode=disabled", "--spring.datasource.url=" + url,
				"--spring.datasource.username=" + user, "--spring.datasource.password=" + password), Stream.of(issuer));
		return SpringApplication.run(AnaDepotApplication.class, args.toArray(String[]::new));
	}
}
