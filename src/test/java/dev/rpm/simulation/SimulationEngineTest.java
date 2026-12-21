package dev.rpm.simulation;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import dev.rpm.readings.RunRecorder;
import dev.rpm.readings.SimulationRun;
import dev.rpm.streaming.RunStream;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class SimulationEngineTest {
    private static final Instant START = Instant.parse("2026-01-15T12:00:00Z");
    private static final UUID ID = UUID.randomUUID();
    private final RunRecorder recorder = mock(RunRecorder.class);
    private final RunStream stream = mock(RunStream.class);
    private final Clock clock = mock(Clock.class);
    private final ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
    private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();
    private final DataSource database = mock(DataSource.class);
    private final java.sql.Connection connection = mock(java.sql.Connection.class);
    private final java.sql.ResultSet result = mock(java.sql.ResultSet.class);
    private final SimulationEngine engine = new SimulationEngine(recorder, stream, clock, new SimpleMeterRegistry(),
            database, scheduler);

    @BeforeEach
    void controlTickTiming() throws Exception {
        var statement = mock(java.sql.Statement.class);
        when(database.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(statement.executeQuery(anyString())).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getBoolean(1)).thenReturn(true);
        engine.initialize();
        when(clock.instant()).thenReturn(START);
        when(clock.millis()).thenReturn(START.toEpochMilli());
        when(recorder.begin(ID)).thenReturn(run("RUNNING", 0));
        when(recorder.recordTick(eq(ID), anyInt(), anyList())).thenReturn(true);
        when(recorder.get(ID)).thenReturn(run("COMPLETED", 6));
        when(stream.subscriptions()).thenReturn(Set.of(ID));
        when(scheduler.schedule(any(Runnable.class), anyLong(), any())).thenAnswer(call -> {
            tasks.add(call.getArgument(0));
            return null;
        });
    }

    @Test
    void lateTicksCatchUpWithoutSkippingOrChangingTheSchedule() {
        engine.start(ID);
        verify(scheduler).schedule(any(Runnable.class), eq(0L), eq(TimeUnit.MILLISECONDS));
        Instant late = START.plusMillis(1250);
        when(clock.instant()).thenReturn(late);
        when(clock.millis()).thenReturn(late.toEpochMilli());
        tasks.remove().run();
        verify(scheduler, times(2)).schedule(any(Runnable.class), eq(0L), eq(TimeUnit.MILLISECONDS));
        tasks.remove().run();
        verify(scheduler).schedule(any(Runnable.class), eq(750L), eq(TimeUnit.MILLISECONDS));
        when(clock.instant()).thenReturn(START.plusSeconds(2));
        tasks.remove().run();
        var order = inOrder(recorder, stream);
        order.verify(recorder).begin(ID);
        order.verify(stream).status(run("RUNNING", 0));
        for (int tick = 1; tick <= 3; tick++) {
            var samples = new VitalGenerator().generateTick(new RunPlan(2, 3, 42), tick,
                    tick == 3 ? START.plusSeconds(2) : late);
            order.verify(recorder).recordTick(ID, tick, samples);
            order.verify(stream).publish(ID, samples);
        }
        order.verify(stream).status(run("COMPLETED", 6));
        assertThat(tasks).isEmpty();
    }

    @Test
    void cancellationInvalidatesAnAlreadyScheduledTick() {
        when(recorder.cancel(ID)).thenReturn(run("CANCELLED", 0));
        engine.start(ID);
        engine.cancel(ID);
        tasks.remove().run();
        verify(recorder, never()).recordTick(any(), anyInt(), anyList());
        verify(stream, never()).publish(any(), anyList());
        assertThat(tasks).isEmpty();
    }

    @Test
    void retryDoesNotRepublishAndRollbackRetriesOnlyTheInterruption() {
        when(recorder.recordTick(eq(ID), eq(1), anyList())).thenReturn(false);
        var outage = new DataAccessResourceFailureException("test outage");
        when(recorder.recordTick(eq(ID), eq(2), anyList())).thenThrow(outage);
        doThrow(outage).doNothing().when(recorder).interrupt(ID);
        when(recorder.get(ID)).thenReturn(run("RUNNING", 2), run("RUNNING", 2), run("INTERRUPTED", 2));
        engine.start(ID);
        tasks.remove().run();
        tasks.remove().run();
        verify(scheduler).schedule(any(Runnable.class), eq(2L), eq(TimeUnit.SECONDS));
        tasks.remove().run();
        verify(recorder, times(2)).interrupt(ID);
        verify(stream).status(run("INTERRUPTED", 2));
        verify(stream, never()).publish(any(), anyList());
        assertThat(tasks).isEmpty();
    }

    @Test
    void aLostWriterSessionStopsTicksAndPreventsMutations() throws Exception {
        engine.start(ID);
        when(connection.createStatement()).thenThrow(new java.sql.SQLException("disconnected"));
        tasks.remove().run();
        verify(recorder, never()).recordTick(any(), anyInt(), anyList());
        verify(recorder, never()).interrupt(any());
        assertThat(tasks).isEmpty();
        assertThatThrownBy(() -> engine.cancel(ID)).isInstanceOf(DataAccessResourceFailureException.class);
        assertThatThrownBy(() -> engine.start(ID)).isInstanceOf(DataAccessResourceFailureException.class);
    }

    @Test
    void aLiveSessionWithoutItsAdvisoryLockCannotPrepare() throws Exception {
        when(result.getBoolean(1)).thenReturn(false);
        assertThatThrownBy(() -> engine.prepare(new RunPlan(2, 3, 42)))
                .isInstanceOf(DataAccessResourceFailureException.class);
        verify(recorder, never()).prepare(any());
    }

    @Test
    void aLostFinalCommitReplyUsesDurableStateWithoutPublishingTwice() {
        when(recorder.recordTick(eq(ID), eq(3), anyList())).thenThrow(
                new DataAccessResourceFailureException("lost final commit reply"));
        engine.start(ID);
        tasks.remove().run();
        tasks.remove().run();
        tasks.remove().run();
        verify(stream, times(2)).publish(eq(ID), anyList());
        verify(recorder).verifyCommittedTick(ID, new VitalGenerator().generateTick(new RunPlan(2, 3, 42), 3, START));
        verify(stream).status(run("COMPLETED", 6));
        verify(recorder, never()).interrupt(ID);
        assertThat(tasks).isEmpty();
    }

    @Test
    void failedPublicationDoesNotStopGenerationAndAStatusAdvertisesTheCommit() {
        doThrow(new IllegalStateException("test send failure")).when(stream).publish(any(), anyList());
        when(recorder.get(ID)).thenReturn(run("RUNNING", 2));
        engine.start(ID);
        tasks.remove().run();
        engine.status();
        verify(stream).status(run("RUNNING", 2));
        assertThat(tasks).hasSize(1);
        verify(recorder, never()).interrupt(any());
    }

    private SimulationRun run(String state, int position) {
        return new SimulationRun(ID, state, 2, 3, 1000, 42, "v1", position, START, START,
                state.equals("RUNNING") ? null : START.plusSeconds(2));
    }
}
