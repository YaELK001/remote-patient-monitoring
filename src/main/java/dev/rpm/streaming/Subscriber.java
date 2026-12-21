package dev.rpm.streaming;

import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;

import dev.rpm.readings.SimulationRun;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/** Only this subscriber's thread may block while sending to its client. */
final class Subscriber {
    final UUID runId;
    final String sessionId;
    private final WebSocketSession socket;
    private final HttpSession owner;
    private final MeterRegistry metrics;
    private final Clock clock;
    private record Outbound(TextMessage message, SimulationRun status) {}

    private final ArrayBlockingQueue<Outbound> queue = new ArrayBlockingQueue<>(500);
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile Thread sender;

    Subscriber(UUID runId, WebSocketSession socket, HttpSession owner, MeterRegistry metrics, Clock clock) {
        this.runId = runId;
        this.socket = socket;
        this.owner = owner;
        this.sessionId = owner.getId();
        this.metrics = metrics;
        this.clock = clock;
    }

    void start(TextMessage ready, SimulationRun snapshot) {
        sender = Thread.startVirtualThread(() -> {
            try {
                send(ready);
                SimulationRun position = snapshot;
                while (!closed.get()) {
                    Outbound next = queue.take();
                    if (next.status() != null) {
                        // Registration can queue an older status before the ready snapshot is read.
                        if (next.status().lastSeq() < position.lastSeq()
                                || phase(next.status()) < phase(position)) {
                            continue;
                        }
                        position = next.status();
                    }
                    send(next.message());
                }
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                close(CloseStatus.SERVER_ERROR);
            }
        });
    }

    private static int phase(SimulationRun run) {
        return switch (run.state()) {
            case "PREPARED" -> 0;
            case "RUNNING" -> 1;
            default -> 2;
        };
    }

    private void send(TextMessage message) throws java.io.IOException {
        if (closed.get() || !active()) {
            close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        var timer = io.micrometer.core.instrument.Timer.start(metrics);
        try {
            socket.sendMessage(message);
        } finally {
            timer.stop(metrics.timer("rpm.send"));
        }
    }

    boolean active() {
        try {
            int seconds = owner.getMaxInactiveInterval();
            return !closed.get() && (seconds <= 0 || clock.millis() - owner.getLastAccessedTime() < seconds * 1000L);
        } catch (IllegalStateException expired) {
            return false;
        }
    }

    int depth() {
        return queue.size();
    }

    void enqueue(TextMessage message, SimulationRun status) {
        if (!closed.get() && !queue.offer(new Outbound(message, status))) {
            metrics.counter("rpm.send.overflow").increment();
            close(CloseStatus.SESSION_NOT_RELIABLE);
        }
    }

    void close(CloseStatus reason) {
        if (closed.compareAndSet(false, true)) {
            queue.clear();
            Thread worker = sender;
            if (worker != null) {
                worker.interrupt();
            }
            Thread.startVirtualThread(() -> {
                try {
                    if (socket.isOpen()) {
                        socket.close(reason);
                    }
                } catch (Exception disconnected) {
                    metrics.counter("rpm.send.close.errors").increment();
                }
            });
        }
    }
}
