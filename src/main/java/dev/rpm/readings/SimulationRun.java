package dev.rpm.readings;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

public record SimulationRun(UUID runId, String state, int patientCount, int plannedTicks, int periodMs,
        int seed, String generatorVersion, int lastSeq, Instant createdAt, Instant startedAt, Instant endedAt) {

    static SimulationRun map(ResultSet row, int index) throws SQLException {
        return new SimulationRun(row.getObject("run_id", UUID.class), row.getString("state"),
                row.getInt("patient_count"), row.getInt("planned_ticks"), row.getInt("period_ms"),
                row.getInt("seed"), row.getString("generator_version"), row.getInt("last_seq"),
                instant(row, "created_at"), instant(row, "started_at"), instant(row, "ended_at"));
    }

    private static Instant instant(ResultSet row, String name) throws SQLException {
        var timestamp = row.getObject(name, OffsetDateTime.class);
        return timestamp == null ? null : timestamp.toInstant();
    }
}
