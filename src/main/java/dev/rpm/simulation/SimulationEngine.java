package dev.rpm.simulation;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import dev.rpm.readings.RunRecorder;
import dev.rpm.readings.SimulationRun;
import dev.rpm.streaming.RunStream;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;

/** Serialize transitions, commits and status publication, never individual socket writes. */
@Service
@Profile("!demo")
@DependsOnDatabaseInitialization
public class SimulationEngine {
    private final RunRecorder recorder;
    private final RunStream stream;
    private final Clock clock;
    private final MeterRegistry metrics;
    private final DataSource database;
    private final VitalGenerator generator = new VitalGenerator();
    private final ScheduledExecutorService scheduler;
    private Connection owner;
    private boolean writerLost;
    private ScheduledFuture<?> nextTick;
    private UUID active;

    @Autowired
    public SimulationEngine(RunRecorder recorder, RunStream stream, Clock clock, MeterRegistry metrics,
            DataSource database) {
        this(recorder, stream, clock, metrics, database, Executors.newSingleThreadScheduledExecutor());
    }

    SimulationEngine(RunRecorder recorder, RunStream stream, Clock clock, MeterRegistry metrics,
            DataSource database, ScheduledExecutorService scheduler) {
        this.recorder = recorder;
        this.stream = stream;
        this.clock = clock;
        this.metrics = metrics;
        this.database = database;
        this.scheduler = scheduler;
    }

    @PostConstruct
    void initialize() throws SQLException {
        owner = database.getConnection();
        try (var statement = owner.createStatement();
                var result = statement.executeQuery("SELECT pg_try_advisory_lock(5394509, 1)")) {
            result.next();
            if (!result.getBoolean(1)) {
                throw new IllegalStateException("Another RPM writer owns this database");
            }
            recorder.interruptAbandonedRuns();
        } catch (Exception failure) {
            owner.close();
            throw failure;
        }
        scheduler.scheduleAtFixedRate(this::status, 5, 5, TimeUnit.SECONDS);
    }

    // A session lock dies with its PostgreSQL connection. A new pooled connection
    // cannot inherit ownership. Only a fresh application startup may reclaim it.
    private boolean ownsWriterLock() {
        if (writerLost) {
            return false;
        }
        try (var statement = owner.createStatement()) {
            statement.setQueryTimeout(2);
            try (var result = statement.executeQuery("""
                    SELECT EXISTS (
                        SELECT FROM pg_locks WHERE locktype = 'advisory'
                          AND pid = pg_backend_pid() AND granted
                          AND classid = 5394509 AND objid = 1 AND objsubid = 2
                    )
                    """)) {
                if (result.next() && result.getBoolean(1)) {
                    return true;
                }
            }
        } catch (SQLException failure) {
            // Treat an unconfirmable lock exactly like a missing one.
        }
        writerLost = true;
        stop();
        metrics.counter("rpm.writer.lock.lost").increment();
        return false;
    }

    private void requireWriterLock() {
        if (!ownsWriterLock()) {
            throw new DataAccessResourceFailureException("Restart RPM to reacquire the database writer lock");
        }
    }

    public synchronized SimulationRun prepare(RunPlan plan) {
        requireWriterLock();
        return recorder.prepare(plan);
    }

    public synchronized SimulationRun start(UUID id) {
        requireWriterLock();
        SimulationRun run;
        try {
            run = recorder.begin(id);
        } catch (DataAccessException | TransactionException failure) {
            if (active == null) {
                reconcileFailure(id, List.of());
            }
            throw failure;
        }
        active = id;
        publishStatus(run);
        schedule(run, 1);
        return run;
    }

    public synchronized SimulationRun cancel(UUID id) {
        requireWriterLock();
        SimulationRun cancelled = recorder.cancel(id);
        if (id.equals(active)) {
            stop();
        }
        publishStatus(cancelled);
        return cancelled;
    }

    private void schedule(SimulationRun run, int tick) {
        long due = run.startedAt().toEpochMilli() + (long) (tick - 1) * run.periodMs();
        // Keep late ticks in sequence, always calculate the next deadline from the original start.
        nextTick = scheduler.schedule(() -> record(run, tick, due), Math.max(0, due - clock.millis()),
                TimeUnit.MILLISECONDS);
    }

    private synchronized void record(SimulationRun run, int tick, long due) {
        UUID id = run.runId();
        if (!id.equals(active) || !ownsWriterLock()) {
            return;
        }
        metrics.timer("rpm.scheduler.lag").record(Duration.ofMillis(Math.max(0, clock.millis() - due)));
        var plan = new RunPlan(run.patientCount(), run.plannedTicks(), run.seed());
        var readings = generator.generateTick(plan, tick, clock.instant());
        boolean committed;
        try {
            committed = metrics.timer("rpm.transaction").record(() -> recorder.recordTick(id, tick, readings));
        } catch (RuntimeException failure) {
            metrics.counter("rpm.recording.failures").increment();
            stop();
            reconcileFailure(id, readings);
            return;
        }

        // A successful return crosses the transactional proxy. Replay handles any delivery failure.
        if (committed) {
            try {
                stream.publish(id, readings);
            } catch (RuntimeException failure) {
                metrics.counter("rpm.publication.failures").increment();
            }
        }
        if (tick == run.plannedTicks()) {
            stop();
            refresh(id);
        } else {
            schedule(run, tick + 1);
        }
    }

    private synchronized void reconcileFailure(UUID id, List<VitalReading> attempted) {
        if (!ownsWriterLock() || id.equals(active)) {
            return;
        }
        try {
            // A lost commit reply can hide a durable tick. Check it without inserting or republishing it.
            SimulationRun durable = recorder.get(id);
            if (!attempted.isEmpty() && durable.lastSeq() >= attempted.getLast().sequence()) {
                try {
                    recorder.verifyCommittedTick(id, attempted);
                } catch (IllegalStateException conflict) {
                    metrics.counter("rpm.recording.conflicts").increment();
                }
            }
            if (durable.state().equals("RUNNING")) {
                recorder.interrupt(id);
            }
            refresh(id);
        } catch (NoSuchElementException missing) {
            // A failed start may have referred to an unknown run.
        } catch (DataAccessException | TransactionException unavailable) {
            if (!scheduler.isShutdown()) {
                scheduler.schedule(() -> reconcileFailure(id, attempted), 2, TimeUnit.SECONDS);
            }
        }
    }

    synchronized void status() {
        for (UUID id : stream.subscriptions()) {
            refresh(id);
        }
    }

    private void refresh(UUID id) {
        try {
            publishStatus(recorder.get(id));
        } catch (DataAccessException | NoSuchElementException unavailable) {
            metrics.counter("rpm.status.failures").increment();
        }
    }

    private void publishStatus(SimulationRun run) {
        try {
            stream.status(run);
        } catch (RuntimeException failure) {
            metrics.counter("rpm.publication.failures").increment();
        }
    }

    private void stop() {
        active = null;
        if (nextTick != null) {
            nextTick.cancel(false);
        }
    }

    @PreDestroy
    synchronized void shutdown() throws SQLException {
        scheduler.shutdownNow();
        try (var statement = owner.createStatement()) {
            statement.execute("SELECT pg_advisory_unlock(5394509, 1)");
        } finally {
            owner.close();
        }
    }
}
