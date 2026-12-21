package dev.rpm.readings;

import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("!demo")
@EnableScheduling
class Retention {
    private final JdbcClient sql;
    private final Clock clock;

    Retention(JdbcClient sql, Clock clock,
            @Value("${spring.datasource.url}") String databaseUrl,
            @Value("${RPM_CLEANUP_DB_USER:}") String cleanupUser,
            @Value("${RPM_CLEANUP_DB_PASSWORD:}") String cleanupPassword) {
        if (cleanupUser.isBlank() != cleanupPassword.isBlank()) {
            throw new IllegalStateException("Supply both RPM_CLEANUP_DB_USER and RPM_CLEANUP_DB_PASSWORD");
        }
        this.sql = cleanupUser.isBlank() ? sql
                : JdbcClient.create(new DriverManagerDataSource(databaseUrl, cleanupUser, cleanupPassword));
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 60000)
    int removeExpiredRuns() {
        return sql.sql("""
                DELETE FROM simulation_run WHERE run_id IN (
                    SELECT run_id FROM simulation_run
                    WHERE state IN ('COMPLETED', 'CANCELLED', 'INTERRUPTED') AND ended_at < ?
                    ORDER BY ended_at LIMIT 10 FOR UPDATE SKIP LOCKED
                )
                """).param(clock.instant().minus(Duration.ofDays(7)).atOffset(ZoneOffset.UTC)).update();
    }
}
