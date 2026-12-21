package dev.rpm.readings;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.stream.IntStream;

import dev.rpm.simulation.RunPlan;
import dev.rpm.simulation.VitalGenerator;
import dev.rpm.simulation.VitalReading;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RunRecorder {
    private static final String READING_FIELDS = """
            SELECT seq, patient_no, tick, generated_at, heart_rate_bpm, spo2_pct, temperature_c
            FROM reading
            """;

    private final JdbcClient sql;
    private final JdbcTemplate batches;
    private final Clock clock;

    public RunRecorder(JdbcClient sql, JdbcTemplate batches, Clock clock) {
        this.sql = sql;
        this.batches = batches;
        this.clock = clock;
    }

    @Transactional
    public UUID start(RunPlan plan, Instant scheduledStart) {
        return insertRun(plan, scheduledStart, "RUNNING");
    }

    @Transactional
    public SimulationRun prepare(RunPlan plan) {
        return get(insertRun(plan, clock.instant(), "PREPARED"));
    }

    private UUID insertRun(RunPlan plan, Instant createdAt, String state) {
        UUID runId = UUID.randomUUID();
        sql.sql("""
                INSERT INTO simulation_run
                    (run_id, state, seed, generator_version, patient_count, planned_ticks,
                     period_ms, created_at, started_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)
                .params(runId, state, plan.seed(), VitalGenerator.VERSION, plan.patientCount(), plan.plannedTicks(),
                        RunPlan.PERIOD_MS, utc(createdAt), state.equals("RUNNING") ? utc(createdAt) : null)
                .update();
        batches.batchUpdate("INSERT INTO simulated_patient (run_id, patient_no) VALUES (?, ?)",
                IntStream.rangeClosed(1, plan.patientCount())
                        .mapToObj(patient -> new Object[]{runId, patient})
                        .toList());
        return runId;
    }

    public SimulationRun get(UUID runId) {
        return sql.sql("SELECT * FROM simulation_run WHERE run_id = ?").param(runId)
                .query(SimulationRun::map).optional().orElseThrow(NoSuchElementException::new);
    }

    public SimulationRun open() {
        return sql.sql("SELECT * FROM simulation_run WHERE state IN ('PREPARED','RUNNING')")
                .query(SimulationRun::map).optional().orElseThrow(NoSuchElementException::new);
    }

    @Transactional
    public SimulationRun begin(UUID runId) {
        int changed = sql.sql("""
                UPDATE simulation_run SET state = 'RUNNING', started_at = GREATEST(created_at, ?)
                WHERE run_id = ? AND state = 'PREPARED' AND generator_version = ?
                """).params(utc(clock.instant()), runId, VitalGenerator.VERSION).update();
        return afterTransition(runId, changed);
    }

    @Transactional
    public SimulationRun cancel(UUID runId) {
        int changed = sql.sql("""
                UPDATE simulation_run SET state = 'CANCELLED', ended_at = GREATEST(created_at, started_at, ?)
                WHERE run_id = ? AND state IN ('PREPARED','RUNNING')
                """).params(utc(clock.instant()), runId).update();
        return afterTransition(runId, changed);
    }

    private SimulationRun afterTransition(UUID runId, int changed) {
        SimulationRun current = get(runId);
        if (changed == 0) {
            throw new IllegalStateException("Transition is unavailable");
        }
        return current;
    }

    @Transactional
    public boolean recordTick(UUID runId, int tick, List<VitalReading> readings) {
        Progress progress = sql.sql("""
                SELECT state, patient_count, planned_ticks, last_seq
                FROM simulation_run
                WHERE run_id = ?
                FOR UPDATE
                """)
                .param(runId)
                .query((row, index) -> new Progress(
                        row.getString("state"), row.getInt("patient_count"),
                        row.getInt("planned_ticks"), row.getInt("last_seq")))
                .optional()
                .orElseThrow(() -> new IllegalArgumentException("Unknown run " + runId));

        if (tick < 1 || tick > progress.plannedTicks() || readings.size() != progress.patientCount()) {
            throw new IllegalArgumentException("A tick must contain one reading per patient in the run");
        }
        int previousSequence = (tick - 1) * progress.patientCount();
        int lastSequence = tick * progress.patientCount();
        for (int index = 0; index < readings.size(); index++) {
            int patientNo = index + 1;
            VitalReading reading = readings.get(index);
            if (reading.patientNo() != patientNo || reading.tick() != tick
                    || reading.sequence() != previousSequence + patientNo) {
                throw new IllegalArgumentException("Readings must match the tick and be ordered by patient");
            }
        }

        // Check a possible retry before enforcing RUNNING. The final tick already completed the run.
        if (progress.lastSequence() >= lastSequence) {
            verifyCommittedTick(runId, readings);
            return false;
        }
        if (!progress.state().equals("RUNNING") || progress.lastSequence() != previousSequence) {
            throw new IllegalStateException("Run is closed or tick is out of order");
        }

        batches.batchUpdate("""
                INSERT INTO reading
                    (run_id, seq, patient_no, tick, generated_at, heart_rate_bpm, spo2_pct, temperature_c)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                readings.stream()
                        .map(reading -> new Object[]{runId, reading.sequence(), reading.patientNo(), reading.tick(),
                                utc(reading.generatedAt()), reading.heartRateBpm(), reading.oxygenSaturationPct(),
                                reading.temperatureC()})
                        .toList());
        boolean complete = tick == progress.plannedTicks();
        sql.sql("""
                UPDATE simulation_run SET last_seq = ?, state = ?, ended_at = ?
                WHERE run_id = ?
                """)
                .params(lastSequence, complete ? "COMPLETED" : "RUNNING",
                        complete ? utc(clock.instant()) : null, runId)
                .update();
        return true;
    }

    public void verifyCommittedTick(UUID runId, List<VitalReading> readings) {
        List<VitalReading> stored = sql.sql(READING_FIELDS + """
                WHERE run_id = ? AND seq BETWEEN ? AND ?
                ORDER BY seq
                """)
                .params(runId, readings.getFirst().sequence(), readings.getLast().sequence())
                .query(RunRecorder::toReading)
                .list();
        if (stored.size() != readings.size()
                || IntStream.range(0, stored.size())
                        .anyMatch(index -> !stored.get(index).matchesSample(readings.get(index)))) {
            throw new IllegalStateException("Retry conflicts with the committed tick");
        }
    }

    public void interrupt(UUID runId) {
        sql.sql("""
                UPDATE simulation_run SET state = 'INTERRUPTED', ended_at = GREATEST(started_at, ?)
                WHERE run_id = ? AND state = 'RUNNING'
                """)
                .params(utc(clock.instant()), runId)
                .update();
    }

    public void interruptAbandonedRuns() {
        sql.sql("""
                UPDATE simulation_run SET state = 'INTERRUPTED', ended_at = GREATEST(started_at, ?)
                WHERE state = 'RUNNING'
                """)
                .param(utc(clock.instant()))
                .update();
    }

    public List<VitalReading> readings(UUID runId) {
        return sql.sql(READING_FIELDS + "WHERE run_id = ? ORDER BY seq")
                .param(runId)
                .query(RunRecorder::toReading)
                .list();
    }

    @Transactional(readOnly = true)
    public List<VitalReading> page(UUID runId, int after, int through, int limit) {
        if (after < 0 || through < after || limit < 1 || limit > 500 || through > get(runId).lastSeq()) {
            throw new IllegalArgumentException("Invalid range");
        }
        return sql.sql(READING_FIELDS + """
                WHERE run_id = ? AND seq > ? AND seq <= ?
                ORDER BY seq LIMIT ?
                """).params(runId, after, through, limit).query(RunRecorder::toReading).list();
    }

    private static OffsetDateTime utc(Instant time) {
        return time.atOffset(ZoneOffset.UTC);
    }

    private static VitalReading toReading(ResultSet row, int rowNumber) throws SQLException {
        return new VitalReading(
                row.getInt("seq"), row.getInt("patient_no"), row.getInt("tick"),
                row.getObject("generated_at", OffsetDateTime.class).toInstant(),
                row.getInt("heart_rate_bpm"), row.getInt("spo2_pct"), row.getBigDecimal("temperature_c"));
    }

    private record Progress(String state, int patientCount, int plannedTicks, int lastSequence) {
    }
}
