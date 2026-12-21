package dev.rpm.streaming;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import dev.rpm.api.ReadingMessage;
import dev.rpm.readings.RunRecorder;
import dev.rpm.readings.SimulationRun;
import dev.rpm.simulation.VitalReading;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("!demo")
public class RunStream extends AbstractWebSocketHandler implements HandshakeInterceptor {
    private final Map<String, Subscriber> clients = new ConcurrentHashMap<>();
    private final Map<String, ArrayDeque<Long>> attempts = new ConcurrentHashMap<>();
    private final RunRecorder recorder;
    private final ObjectMapper json;
    private final MeterRegistry metrics;
    private final Clock clock;
    private final String origin;

    public RunStream(RunRecorder recorder, ObjectMapper json, MeterRegistry metrics, Clock clock,
            @Value("${RPM_ORIGIN:}") String origin) {
        this.recorder = recorder;
        this.json = json;
        this.metrics = metrics;
        this.clock = clock;
        this.origin = origin;
        metrics.gauge("rpm.connections", clients, Map::size);
        metrics.gauge("rpm.queue.depth", clients,
                map -> map.values().stream().mapToInt(Subscriber::depth).max().orElse(0));
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
            WebSocketHandler handler, Map<String, Object> attributes) {
        var servlet = ((ServletServerHttpRequest) request).getServletRequest();
        HttpSession owner = servlet.getSession(false);
        String expected = origin.isBlank()
                ? servlet.getScheme() + "://127.0.0.1:" + servlet.getLocalPort() : origin;
        if (owner == null || request.getPrincipal() == null || !expected.equals(request.getHeaders().getOrigin())) {
            response.setStatusCode(HttpStatus.FORBIDDEN);
            return false;
        }
        if (!allowed(owner.getId())) {
            response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
            return false;
        }
        try {
            String path = request.getURI().getPath();
            UUID id = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
            recorder.get(id);
            attributes.put("run", id);
            attributes.put("owner", owner);
            return true;
        } catch (IllegalArgumentException | NoSuchElementException missing) {
            response.setStatusCode(HttpStatus.NOT_FOUND);
        } catch (DataAccessException failure) {
            response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
        }
        return false;
    }

    private synchronized boolean allowed(String sessionId) {
        long now = clock.millis();
        var recent = attempts.computeIfAbsent(sessionId, key -> new ArrayDeque<>());
        while (!recent.isEmpty() && recent.getFirst() <= now - 60_000) {
            recent.removeFirst();
        }
        if (recent.size() >= 30 || full(sessionId)) {
            return false;
        }
        recent.addLast(now);
        return true;
    }

    private boolean full(String sessionId) {
        return clients.size() >= 20
                || clients.values().stream().filter(client -> client.sessionId.equals(sessionId)).count() >= 2;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler handler,
            Exception exception) {
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) {
        if (socket instanceof NativeWebSocketSession nativeSocket) {
            var session = nativeSocket.getNativeSession(jakarta.websocket.Session.class);
            if (session != null) {
                session.getUserProperties().put("org.apache.tomcat.websocket.BLOCKING_SEND_TIMEOUT", 5000L);
            }
        }
        var id = (UUID) socket.getAttributes().get("run");
        var owner = (HttpSession) socket.getAttributes().get("owner");
        Subscriber client = new Subscriber(id, socket, owner, metrics, clock);
        synchronized (this) {
            if (full(client.sessionId)) {
                client.close(CloseStatus.POLICY_VIOLATION);
                return;
            }
            clients.put(socket.getId(), client);
        }
        // The socket queues concurrent commits before this snapshot, but always writes ready first.
        try {
            SimulationRun snapshot = recorder.get(id);
            client.start(control("ready", snapshot), snapshot);
        } catch (RuntimeException failure) {
            clients.remove(socket.getId());
            client.close(CloseStatus.SERVER_ERROR);
        }
    }

    @Override
    public void handleMessage(WebSocketSession socket, WebSocketMessage<?> message) {
        if (!(message instanceof org.springframework.web.socket.PongMessage)) {
            remove(socket, CloseStatus.POLICY_VIOLATION);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        remove(socket, status);
    }

    @Override
    public void handleTransportError(WebSocketSession socket, Throwable exception) {
        remove(socket, CloseStatus.SERVER_ERROR);
    }

    private void remove(WebSocketSession socket, CloseStatus status) {
        Subscriber client = clients.remove(socket.getId());
        if (client != null) {
            client.close(status);
        }
    }

    public void closeSession(String sessionId) {
        attempts.remove(sessionId);
        clients.values().removeIf(client -> {
            if (!client.sessionId.equals(sessionId)) {
                return false;
            }
            client.close(CloseStatus.POLICY_VIOLATION);
            return true;
        });
    }

    public Set<UUID> subscriptions() {
        return clients.values().stream().map(client -> client.runId).collect(Collectors.toSet());
    }

    public void publish(UUID id, List<VitalReading> readings) {
        for (VitalReading reading : readings) {
            broadcast(id, new TextMessage(json.writeValueAsString(new ReadingMessage(id, reading))), null);
        }
    }

    public void status(SimulationRun run) {
        broadcast(run.runId(), control("status", run), run);
    }

    private TextMessage control(String type, SimulationRun run) {
        return new TextMessage(json.writeValueAsString(
                new Control(type, run.runId(), run.state(), run.lastSeq())));
    }

    private void broadcast(UUID id, TextMessage message, SimulationRun status) {
        for (Subscriber client : clients.values()) {
            if (client.runId.equals(id)) {
                client.enqueue(message, status);
            }
        }
    }

    private record Control(String type, UUID runId, String state, int lastSeq) {}
}
