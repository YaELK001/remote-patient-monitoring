package dev.rpm.streaming;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import dev.rpm.readings.RunRecorder;
import dev.rpm.readings.SimulationRun;
import dev.rpm.simulation.RunPlan;
import dev.rpm.simulation.VitalGenerator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class RunStreamTest {
    private static final UUID ID = UUID.randomUUID();
    private final Clock clock = Clock.fixed(Instant.parse("2026-01-15T12:00:00Z"), ZoneOffset.UTC);
    private final RunRecorder recorder = mock(RunRecorder.class);
    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final RunStream stream = new RunStream(recorder, JsonMapper.builder().build(), metrics, clock, "");
    private final SimulationRun running = new SimulationRun(ID, "RUNNING", 2, 3, 1000, 42, "v1",
            2, clock.instant(), clock.instant(), null);

    @Test
    void commitDuringSubscriptionDeliversReadyFirstAndBuffersTheCommit() throws Exception {
        var socket = socket("viewer");
        var frames = capture(socket);
        when(recorder.get(ID)).thenAnswer(call -> {
            stream.publish(ID, new VitalGenerator().generateTick(new RunPlan(2, 3, 42), 1, clock.instant()));
            return running;
        });
        stream.afterConnectionEstablished(socket);
        assertThat(frames.poll(2, TimeUnit.SECONDS)).contains("\"type\":\"ready\"", "\"lastSeq\":2");
        assertThat(frames.poll(2, TimeUnit.SECONDS)).contains("\"seq\":1");
        assertThat(frames.poll(2, TimeUnit.SECONDS)).contains("\"seq\":2");
        stream.closeSession("viewer");
    }

    @Test
    void queuedStatusCannotRollBackTheReadySnapshot() throws Exception {
        var socket = socket("viewer");
        var frames = capture(socket);
        when(recorder.get(ID)).thenAnswer(call -> {
            stream.status(new SimulationRun(ID, "PREPARED", 2, 3, 1000, 42, "v1",
                    0, clock.instant(), null, null));
            stream.status(running);
            return new SimulationRun(ID, "CANCELLED", 2, 3, 1000, 42, "v1",
                    2, clock.instant(), clock.instant(), clock.instant());
        });
        stream.afterConnectionEstablished(socket);
        stream.status(recorder.get(ID));
        assertThat(frames.poll(2, TimeUnit.SECONDS)).contains("\"type\":\"ready\"", "CANCELLED", "\"lastSeq\":2");
        assertThat(frames.poll(2, TimeUnit.SECONDS)).contains("\"type\":\"status\"", "CANCELLED", "\"lastSeq\":2");
        stream.closeSession("viewer");
    }

    @Test
    void overflowingOneBlockedSubscriberDoesNotBlockAnother() throws Exception {
        var blocked = socket("slow");
        var healthy = socket("fast");
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            started.countDown();
            release.await(5, TimeUnit.SECONDS);
            return null;
        }).when(blocked).sendMessage(any());
        when(recorder.get(ID)).thenReturn(running);
        var received = capture(healthy);
        stream.afterConnectionEstablished(blocked);
        stream.afterConnectionEstablished(healthy);
        try {
            assertThat(started.await(2, TimeUnit.SECONDS)).isTrue();
            assertThat(received.poll(2, TimeUnit.SECONDS)).contains("ready");
            for (int i = 0; i < 501; i++) {
                stream.status(running);
                assertThat(received.poll(2, TimeUnit.SECONDS)).contains("status");
            }
            verify(blocked, timeout(2000)).close(CloseStatus.SESSION_NOT_RELIABLE);
            verify(healthy, never()).close(any());
            assertThat(metrics.counter("rpm.send.overflow").count()).isEqualTo(1);
        } finally {
            release.countDown();
            stream.closeSession("slow");
            stream.closeSession("fast");
        }
    }

    @Test
    void idleSessionCannotReceiveFurtherMessages() throws Exception {
        var socket = socket("viewer");
        var owner = (HttpSession) socket.getAttributes().get("owner");
        when(owner.getMaxInactiveInterval()).thenReturn(60);
        when(owner.getLastAccessedTime()).thenReturn(clock.millis());
        when(recorder.get(ID)).thenReturn(running);
        var frames = capture(socket);
        stream.afterConnectionEstablished(socket);
        assertThat(frames.poll(2, TimeUnit.SECONDS)).contains("ready");
        when(owner.getLastAccessedTime()).thenReturn(clock.millis() - 60_000);
        stream.status(running);
        verify(socket, timeout(2000)).close(CloseStatus.POLICY_VIOLATION);
        assertThat(frames).isEmpty();
    }

    private WebSocketSession socket(String name) {
        var owner = mock(HttpSession.class);
        when(owner.getId()).thenReturn(name);
        var socket = mock(WebSocketSession.class);
        when(socket.isOpen()).thenReturn(true);
        when(socket.getId()).thenReturn(name);
        when(socket.getAttributes()).thenReturn(Map.of("owner", owner, "run", ID));
        return socket;
    }

    private LinkedBlockingQueue<String> capture(WebSocketSession socket) throws Exception {
        var frames = new LinkedBlockingQueue<String>();
        doAnswer(call -> {
            frames.add(call.getArgument(0, TextMessage.class).getPayload());
            return null;
        }).when(socket).sendMessage(any());
        return frames;
    }
}
