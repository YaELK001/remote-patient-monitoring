package dev.rpm.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import dev.rpm.readings.RunRecorder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Profile("demo")
class DemoRunner implements ApplicationRunner {
    private final RunRecorder recorder;
    private final JdbcTemplate database;
    private final Clock clock;
    private final RunPlan plan;
    private final VitalGenerator generator = new VitalGenerator();

    DemoRunner(RunRecorder recorder, JdbcTemplate database, Clock clock,
            @Value("${rpm.demo.patient-count:2}") int patientCount,
            @Value("${rpm.demo.planned-ticks:3}") int plannedTicks,
            @Value("${rpm.demo.seed:42}") int seed) {
        this.recorder = recorder;
        this.database = database;
        this.clock = clock;
        this.plan = new RunPlan(patientCount, plannedTicks, seed);
    }

    @Override
    public void run(ApplicationArguments arguments) {
        database.execute((ConnectionCallback<Void>) connection -> {
            // Hold one session lock while individual ticks commit on separate connections.
            if (!writerLock(connection, "SELECT pg_try_advisory_lock(5394509, 1)")) {
                throw new IllegalStateException("Another RPM demo is already running on this database");
            }
            try {
                recorder.interruptAbandonedRuns();
                recordDemo();
            } finally {
                writerLock(connection, "SELECT pg_advisory_unlock(5394509, 1)");
            }
            return null;
        });
    }

    private void recordDemo() {
        long startNanos = System.nanoTime();
        Instant scheduledStart = clock.instant();
        UUID runId = recorder.start(plan, scheduledStart);
        try {
            for (int tick = 1; tick <= plan.plannedTicks(); tick++) {
                long due = startNanos + TimeUnit.MILLISECONDS.toNanos((long) (tick - 1) * RunPlan.PERIOD_MS);
                TimeUnit.NANOSECONDS.sleep(due - System.nanoTime());
                recorder.recordTick(runId, tick, generator.generateTick(plan, tick, clock.instant()));
            }
        } catch (InterruptedException stopped) {
            IllegalStateException failure = new IllegalStateException("Simulation was interrupted", stopped);
            try {
                markInterrupted(runId, failure);
            } finally {
                Thread.currentThread().interrupt();
            }
            throw failure;
        } catch (RuntimeException failure) {
            markInterrupted(runId, failure);
            throw failure;
        }

        List<VitalReading> stored = recorder.readings(runId);
        System.out.printf(Locale.ROOT, "%nRPM demo %s | seed %d | %d of %d readings committed%n",
                runId, plan.seed(), stored.size(), plan.expectedReadings());
        System.out.println("seq | tick | patient | heart rate | oxygen saturation | temperature");
        for (VitalReading reading : stored) {
            System.out.printf(Locale.ROOT, "%3d | %4d | %7d | %7d bpm | %17d%% | %9s °C%n",
                    reading.sequence(), reading.tick(), reading.patientNo(), reading.heartRateBpm(),
                    reading.oxygenSaturationPct(), reading.temperatureC());
        }
    }

    private void markInterrupted(UUID runId, RuntimeException failure) {
        try {
            recorder.interrupt(runId);
        } catch (RuntimeException updateFailure) {
            failure.addSuppressed(updateFailure);
        }
    }

    private static boolean writerLock(Connection connection, String query) throws SQLException {
        try (var statement = connection.createStatement(); var result = statement.executeQuery(query)) {
            result.next();
            return result.getBoolean(1);
        }
    }
}
