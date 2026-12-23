package net.nex.discordlink.mcapi;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class McapiClientTest {

    private HttpServer server;
    private String url;
    private volatile int status = 200;
    private final BlockingQueue<JsonObject> actions = new LinkedBlockingQueue<>();
    private final BlockingQueue<JsonObject> events = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> seen = new LinkedBlockingQueue<>();
    private final Recorder recorder = new Recorder();
    private McapiClient client;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/api/v1/plugin/", this::answer);
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new McapiClient(url, "1.1.0", "mcl_key", recorder, 20);
    }

    @AfterEach
    void stop() {
        client.stop();
        server.stop(0);
    }

    /** Like the real one: waits for an action when asked to, answers at once otherwise. */
    private void answer(HttpExchange exchange) throws IOException {
        JsonObject body = new JsonParser().parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        String path = exchange.getRequestURI().getPath();
        JsonObject answer = new JsonObject();
        if (status != 200) {
            answer.addProperty("code", status == 401 ? "KEY_UNKNOWN" : "CODE_UNKNOWN");
        } else if (path.endsWith("/connect")) {
            seen.add(body.toString());
            answer.addProperty("key", "mcl_new");
            answer.addProperty("name", "Minecraft");
            answer.addProperty("guild", "Türkçe Sunucu");
        } else {
            assertEquals("Bearer mcl_key", exchange.getRequestHeaders().getFirst("Authorization"));
            if (body.has("events")) body.getAsJsonArray("events").forEach(event -> events.add(event.getAsJsonObject()));
            JsonArray list = new JsonArray();
            int wait = body.has("wait") ? body.get("wait").getAsInt() : 0;
            try {
                JsonObject action = wait > 0 ? actions.poll(300, TimeUnit.MILLISECONDS) : null;
                if (action != null) list.add(action);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            JsonArray wanted = new JsonArray();
            wanted.add("chat");
            answer.add("events", wanted);
            answer.add("actions", list);
            answer.addProperty("guild", "Türkçe Sunucu");
        }
        byte[] bytes = answer.toString().getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    @Test
    void aCodeIsExchangedForAKey() throws Exception {
        McapiClient.Connection connection = McapiClient.connect(url, "1.1.0", "ABCD-EFGH", null);
        assertEquals(new McapiClient.Connection("mcl_new", "Minecraft", "Türkçe Sunucu"), connection);
        assertFalse(seen.take().contains("name"));
        status = 404;
        McapiClient.RefusedException refused = assertThrows(McapiClient.RefusedException.class,
                () -> McapiClient.connect(url, "1.1.0", "ABCD-EFGH", "Survival"));
        assertEquals("CODE_UNKNOWN", refused.code());
    }

    @Test
    void actionsArriveAndEventsAreSent() throws Exception {
        client.start();
        assertEquals("up", recorder.states.poll(5, TimeUnit.SECONDS));
        assertEquals("Türkçe Sunucu", client.guild());
        assertTrue(client.wants("chat"));
        assertFalse(client.wants("death"));
        JsonObject say = new JsonObject();
        say.addProperty("type", "say");
        say.addProperty("text", "şğü 👋");
        actions.add(say);
        assertEquals("şğü 👋", McapiClient.text(recorder.actions.poll(5, TimeUnit.SECONDS), "text"));
        JsonObject chat = new JsonObject();
        chat.addProperty("text", "<selam>");
        client.send(chat, false);
        JsonObject sent = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(sent);
        assertEquals("<selam>", McapiClient.text(sent, "text"));
    }

    @Test
    void aRemovedKeyEndsTheConnectionOnce() throws Exception {
        client.start();
        assertEquals("up", recorder.states.poll(5, TimeUnit.SECONDS));
        status = 401;
        assertEquals("removed", recorder.states.poll(5, TimeUnit.SECONDS));
        assertFalse(client.isConnected());
        assertEquals(null, recorder.states.poll(400, TimeUnit.MILLISECONDS));
    }

    @Test
    void requestsStaySmall() {
        Deque<JsonObject> queue = new ArrayDeque<>();
        for (int i = 0; i < 100; i++) {
            JsonObject event = new JsonObject();
            event.addProperty("text", "ş".repeat(i < 50 ? 1 : 1000));
            queue.add(event);
        }
        List<JsonObject> first = McapiClient.takeBatch(queue);
        assertEquals(McapiClient.EVENTS_MAX, first.size());
        assertTrue(McapiClient.takeBatch(queue).size() < 25);
        while (!queue.isEmpty()) assertFalse(McapiClient.takeBatch(queue).isEmpty());
    }

    @Test
    void theKeyOnlyTravelsEncrypted() {
        assertEquals("mcapi.tr", McapiClient.baseUri("").getHost());
        assertEquals("127.0.0.1", McapiClient.baseUri("http://127.0.0.1:5998").getHost());
        for (String bad : List.of("http://mcapi.tr", "ftp://mcapi.tr", "mcapi.tr", "file:///etc/passwd")) {
            assertThrows(IllegalArgumentException.class, () -> McapiClient.baseUri(bad), bad);
        }
    }

    private static final class Recorder implements McapiClient.Handler {
        private final BlockingQueue<JsonObject> actions = new LinkedBlockingQueue<>();
        private final BlockingQueue<String> states = new LinkedBlockingQueue<>();

        @Override
        public void onAction(JsonObject action) {
            actions.add(action);
        }

        @Override
        public void onState(boolean connected) {
            states.add(connected ? "up" : "down");
        }

        @Override
        public void onRemoved() {
            states.add("removed");
        }

        @Override
        public int players() {
            return 3;
        }

        @Override
        public int maxPlayers() {
            return 20;
        }
    }
}
