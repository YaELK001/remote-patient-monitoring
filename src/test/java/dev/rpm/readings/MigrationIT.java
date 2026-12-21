package dev.rpm.readings;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.assertj.core.api.Assertions.assertThat;

class MigrationIT {
    @Test
    void preservesLegacyPlansAndRejectsAnInvalidUpgradeWithoutRewritingHistory() throws SQLException {
        var url = System.getenv("RPM_TEST_DB_URL");
        if (url == null || url.isBlank()) {
            try (var postgres = new PostgreSQLContainer("postgres:18.7")) {
                postgres.start();
                upgrade(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
            }
        } else {
            upgrade(url, System.getenv().getOrDefault("RPM_TEST_DB_USER", "rpm"),
                    System.getenv().getOrDefault("RPM_TEST_DB_PASSWORD", ""));
        }
    }

    private void upgrade(String url, String user, String password) throws SQLException {
        var schema = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        var config = Flyway.configure().dataSource(url, user, password).defaultSchema(schema);
        try (var db = DriverManager.getConnection(url, user, password);
                var sql = db.createStatement()) {
            try {
                config.target("1").load().migrate();
                sql.execute("SET search_path TO " + schema);
                sql.execute("""
                        INSERT INTO simulation_run (run_id,state,seed,generator_version,patient_count,
                            planned_ticks,period_ms,created_at,ended_at)
                        VALUES (gen_random_uuid(),'CANCELLED',42,'v1',10,300,1000,'2026-01-02','2026-01-02'),
                               (gen_random_uuid(),'CANCELLED',43,'v1',10,300,1000,'2026-01-02','2026-01-01')
                        """);
                var latest = Flyway.configure().dataSource(url,user,password).defaultSchema(schema).load();
                assertThrows(FlywayException.class, latest::migrate);
                try (var result = sql.executeQuery("SELECT seed FROM simulation_run WHERE ended_at < created_at")) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getInt(1)).isEqualTo(43);
                }
                // Remove only the intentionally invalid fixture inside this disposable test schema.
                sql.execute("DELETE FROM simulation_run WHERE seed=43");
                assertThat(latest.migrate().migrationsExecuted).isEqualTo(2);
                try (var result = sql.executeQuery("SELECT seed FROM simulation_run WHERE started_at IS NULL")) {
                    assertThat(result.next()).isTrue();
                    assertThat(result.getInt(1)).isEqualTo(42);
                }
                var denied = assertThrows(SQLException.class, () -> sql.execute("UPDATE simulation_run SET seed=0"));
                assertThat(denied.getSQLState()).isEqualTo("23514");
            } finally {
                sql.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            }
        }
    }
}
