package dev.rpm.readings;

import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Real cookie, CSRF, HTTP and WebSocket boundaries, independent of browser rendering. */
final class BrowserSession implements AutoCloseable, WebSocket.Listener {
    static final String PLAN = "{\"seed\":42,\"patientCount\":2,\"plannedTicks\":3}";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private final HttpClient client = HttpClient.newBuilder()
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private final LinkedBlockingQueue<JsonNode> messages = new LinkedBlockingQueue<>();
    private final CompletableFuture<WebSocket> closed = new CompletableFuture<>();
    private final URI base;
    private String header;
    private String token;
    private WebSocket socket;

    BrowserSession(int port) {
        base = URI.create("http://127.0.0.1:" + port);
    }

    static JsonNode json(HttpResponse<String> response) {
        return JSON.readTree(response.body());
    }

    void login(String user) throws Exception {
        String csrf = json(get("/api/v1/csrf")).get("csrfToken").asString();
        String credentials = "username=" + user + "&password=test-" + user
                + "&_csrf=" + URLEncoder.encode(csrf, StandardCharsets.UTF_8);
        var login = send(request("/login").header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(credentials)));
        assertThat(login.statusCode()).isEqualTo(302);
        var session = json(get("/api/v1/session"));
        assertThat(session.get("username").asString()).isEqualTo(user);
        header = session.get("csrfHeader").asString();
        token = session.get("csrfToken").asString();
    }

    void logout() throws Exception {
        assertThat(post("/logout", "").statusCode()).isEqualTo(302);
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(10));
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws IOException, InterruptedException {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> get(String path) throws Exception {
        return send(request(path));
    }

    HttpResponse<String> post(String path, String body) throws Exception {
        return send(jsonRequest(path, body).header(header, token));
    }

    HttpResponse<String> postWithoutToken(String path, String body) throws Exception {
        return send(jsonRequest(path, body));
    }

    private HttpRequest.Builder jsonRequest(String path, String body) {
        return request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
    }

    void race(String path, String body, int expectedSuccess) throws Exception {
        var request = jsonRequest(path, body).header(header, token).build();
        var first = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        var second = client.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        assertThat(List.of(first.get().statusCode(), second.get().statusCode()))
                .containsExactlyInAnyOrder(expectedSuccess, 409);
    }

    void rejectForeignOrigin(String id) {
        assertThatThrownBy(() -> connect(id, "https://foreign.invalid"))
                .hasCauseInstanceOf(WebSocketHandshakeException.class)
                .cause().isInstanceOfSatisfying(WebSocketHandshakeException.class, failure ->
                        assertThat(failure.getResponse().statusCode()).isEqualTo(403));
    }

    WebSocket connect(String id) throws Exception {
        socket = connect(id, base.toString());
        return socket;
    }

    private WebSocket connect(String id, String origin) throws Exception {
        URI uri = URI.create("ws://" + base.getAuthority() + "/ws/v1/runs/" + id);
        return client.newWebSocketBuilder().header("Origin", origin).buildAsync(uri, this)
                .get(5, TimeUnit.SECONDS);
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
        messages.add(JSON.readTree(data.toString()));
        ws.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
        closed.complete(ws);
        return null;
    }

    JsonNode next(String type) throws InterruptedException {
        JsonNode frame = messages.poll(5, TimeUnit.SECONDS);
        assertThat(frame).isNotNull();
        assertThat(frame.get("type").asString()).isEqualTo(type);
        return frame;
    }

    List<JsonNode> readUntilComplete() throws InterruptedException {
        List<JsonNode> live = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            var frame = messages.poll(5, TimeUnit.SECONDS);
            assertThat(frame).isNotNull();
            if (frame.get("type").asString().equals("reading")) {
                live.add(frame);
            } else if (frame.get("state").asString().equals("COMPLETED")) {
                assertThat(frame.get("lastSeq").asInt()).isEqualTo(6);
                return live;
            }
        }
        throw new AssertionError("Terminal status did not arrive");
    }

    void awaitClose(WebSocket ws) throws Exception {
        assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(ws);
    }

    @Override
    public void close() {
        if (socket != null) {
            socket.abort();
        }
        client.close();
    }
}
