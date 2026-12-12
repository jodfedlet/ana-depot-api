package com.anadepot.infra;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Flyway ran the production migrations on an empty PostgreSQL, in order, successfully. (Hibernate's {@code ddl-auto=validate}
 * additionally proves every entity matches the migrated schema: the context could not start otherwise.)
 */
class FlywayMigrationIntegrationTest extends AbstractIntegrationTest {

	@Autowired Flyway flyway;

	@Test
	void allMigrationsAreAppliedInOrderWithoutAnythingPending() {
		var all = flyway.info().all();
		assertThat(all).extracting(m -> m.getVersion().getVersion()).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "11", "12", "13", "14", "15", "16", "17", "18", "19", "20", "21", "22", "23", "24", "25", "26", "27", "28", "29", "30", "31", "32", "33");
		assertThat(all).extracting(m -> m.getDescription()).containsExactly("catalog", "customers and inventory", "reservations", "payments and ledger", "platform", "store settings", "catalog search", "catalog fulltext search", "customer accounts", "product image object key", "data api lockdown", "reservation terms", "customer version", "online payments", "staff invitations", "notifications", "staff roles", "staff recovery codes", "notification outcomes", "observed refunds", "user accounts", "reservation abuse controls", "identity managed staff", "account identity and account notifications", "manual payments", "staff role admin", "product sku optional", "reservation status preparing", "product sku required again", "product sku optional", "english account language", "orders delivery", "structured delivery address");
		assertThat(Arrays.stream(all).map(m -> m.getState())).containsOnly(MigrationState.SUCCESS);
		assertThat(flyway.info().pending()).isEmpty();
		assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("33");
	}

	@Test
	void theAppliedMigrationsValidateAgainstTheirChecksums_noRepairNeeded() {
		flyway.validate();   // throws if a released migration was edited
	}
}
