package net.nex.discordlink.mcapi;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Connection to the MCAPI.TR Discord bot. This server only calls out: one request waits for what the
 * bot has to say, a second one sends what happened in the game about once a second. No port is opened
 * and no Discord token is needed. Does not use Bukkit, so it can be tested on its own.
 */
public final class McapiClient {

    public static final String DEFAULT_URL = "https://mcapi.tr";
    static final int EVENTS_MAX = 60;
    static final int BODY_MAX_BYTES = 40_000;
    static final int QUEUE_MAX = 500;
    private static final int WAIT_MILLIS = 20_000;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(35);
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    /** Called from the client's own threads, never from the server's main thread. */
    public interface Handler {
        void onAction(JsonObject action);

        /** The connection came up or went down. */
        void onState(boolean connected);

        /** The key no longer works: the server was disconnected in Discord. The client has stopped. */
        void onRemoved();

        int players();

        int maxPlayers();
    }

    /** The answer to a connection code. */
    public record Connection(String key, String name, String guild) {
    }

    /** The bot refused; {@link #code()} says why (CODE_UNKNOWN, TOO_MANY, ...). */
    public static final class RefusedException extends IOException {
        private final int status;
        private final String code;

        RefusedException(int status, String code) {
            super("HTTP " + status + (code.isEmpty() ? "" : " " + code));
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }

        /** Worth sending again: too many requests, or the other side is restarting. */
        boolean temporary() {
            return status == 429 || status >= 500;
        }
    }

    private final URI base;
    private final String version;
    private final String key;
    private final Handler handler;
    private final long flushMillis;
    private final HttpClient http = newHttpClient();
    private final Deque<JsonObject> queue = new ArrayDeque<>();
    private final Object signal = new Object();
    private boolean flushNow;
    private volatile boolean running;
    private volatile boolean connected;
    private volatile String guild = "";
    private volatile Set<String> wanted = Set.of();
    private Thread poller;
    private Thread sender;

    public McapiClient(String url, String version, String key, Handler handler) {
        this(url, version, key, handler, 1000L);
    }

    McapiClient(String url, String version, String key, Handler handler, long flushMillis) {
        this.base = baseUri(url);
        this.version = version;
        this.key = key;
        this.handler = handler;
        this.flushMillis = flushMillis;
    }

    /**
     * Exchanges a one-time code for a key. Blocks; not for the main thread.
     *
     * @param name what this server is called in Discord, or null to let the bot choose
     */
    public static Connection connect(String url, String version, String code, String name) throws IOException, InterruptedException {
        JsonObject body = new JsonObject();
        body.addProperty("code", code);
        body.addProperty("version", version);
        if (name != null && !name.isBlank()) body.addProperty("name", name.trim());
        JsonObject answer = post(newHttpClient(), baseUri(url), version, "connect", null, body);
        String key = text(answer, "key");
        if (key.isEmpty()) throw new IOException("No key in the answer");
        return new Connection(key, text(answer, "name"), text(answer, "guild"));
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        poller = thread("NexDiscordLink-MCAPI-poll", this::poll);
        sender = thread("NexDiscordLink-MCAPI-send", this::sendLoop);
    }

    public synchronized void stop() {
        running = false;
        if (poller != null) poller.interrupt();
        if (sender != null) sender.interrupt();
        setConnected(false);
    }

    /** Tells the bot to forget this server. Blocks; not for the main thread. */
    public void disconnect() throws IOException, InterruptedException {
        post(http, base, version, "disconnect", key, new JsonObject());
    }

    public boolean isConnected() {
        return connected;
    }

    /** Name of the Discord server, empty until the first answer. */
    public String guild() {
        return guild;
    }

    /** Whether the bot shows this kind of game event (chat, join, quit, death, advancement) somewhere. */
    public boolean wants(String type) {
        return connected && wanted.contains(type);
    }

    /** Queues an event; "now" is for answers someone is waiting for. */
    public void send(JsonObject event, boolean now) {
        synchronized (signal) {
            queue.addLast(event);
            while (queue.size() > QUEUE_MAX) queue.removeFirst();
            if (now) flushNow = true;
            signal.notifyAll();
        }
    }

    // --- the two loops -------------------------------------------------------------

    private void poll() {
        int failures = 0;
        while (running) {
            JsonObject body = new JsonObject();
            // The first answer comes at once, so the console can say that the connection works.
            body.addProperty("wait", connected ? WAIT_MILLIS : 0);
            try {
                receive(sync(body));
                failures = 0;
            } catch (InterruptedException exception) {
                return;
            } catch (RefusedException exception) {
                if (exception.status() == 401) {
                    removed();
                    return;
                }
                failures = pauseAfter(failures);
            } catch (IOException | RuntimeException exception) {
                failures = pauseAfter(failures);
            }
        }
    }

    /** 2, 4, 8 ... 60 seconds with some spread, so that not all servers come back at the same moment. */
    private int pauseAfter(int failures) {
        // A single hiccup, such as a restart of the bot, is not worth a line in the console.
        if (failures > 0) setConnected(false);
        long seconds = Math.min(60, 2L << Math.min(failures, 5));
        long millis = seconds * 750 + ThreadLocalRandom.current().nextLong(seconds * 500);
        try {
            Thread.sleep(millis);
        } catch (InterruptedException exception) {
            running = false;
        }
        return failures + 1;
    }

    private void sendLoop() {
        while (running) {
            List<JsonObject> batch;
            try {
                synchronized (signal) {
                    while (queue.isEmpty()) signal.wait();
                    if (!flushNow) signal.wait(flushMillis);
                    flushNow = false;
                    batch = takeBatch(queue);
                }
                if (batch.isEmpty()) continue;
                JsonObject body = new JsonObject();
                JsonArray events = new JsonArray();
                batch.forEach(events::add);
                body.add("events", events);
                receive(sync(body));
            } catch (InterruptedException exception) {
                return;
            } catch (IOException | RuntimeException exception) {
                // The waiting request notices a removed key and a lost connection; what could not be
                // sent is only game chat and is not worth sending minutes later.
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException interrupted) {
                    return;
                }
            }
        }
    }

    /** As many events as one request may carry. */
    static List<JsonObject> takeBatch(Deque<JsonObject> queue) {
        List<JsonObject> batch = new ArrayList<>();
        int size = 0;
        while (!queue.isEmpty() && batch.size() < EVENTS_MAX) {
            size += GSON.toJson(queue.peekFirst()).getBytes(StandardCharsets.UTF_8).length + 1;
            if (size > BODY_MAX_BYTES && !batch.isEmpty()) break;
            batch.add(queue.removeFirst());
        }
        return batch;
    }

    private JsonObject sync(JsonObject body) throws IOException, InterruptedException {
        body.addProperty("version", version);
        body.addProperty("players", handler.players());
        body.addProperty("max", handler.maxPlayers());
        return post(http, base, version, "sync", key, body);
    }

    private void receive(JsonObject answer) {
        if (!running) return;
        guild = text(answer, "guild");
        Set<String> types = new java.util.HashSet<>();
        for (JsonElement type : array(answer, "events")) types.add(type.getAsString());
        wanted = Set.copyOf(types);
        setConnected(true);
        for (JsonElement action : array(answer, "actions")) {
            if (action.isJsonObject()) handler.onAction(action.getAsJsonObject());
        }
    }

    private void setConnected(boolean now) {
        boolean changed;
        synchronized (signal) {
            changed = connected != now;
            connected = now;
        }
        if (changed && running) handler.onState(now);
    }

    private void removed() {
        running = false;
        connected = false;
        sender.interrupt();
        handler.onRemoved();
    }

    // --- HTTP ------------------------------------------------------------------------

    private static JsonObject post(HttpClient http, URI base, String version, String action, String key, JsonObject body)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve("/api/v1/plugin/" + action))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("User-Agent", "NexDiscordLink/" + version)
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body), StandardCharsets.UTF_8));
        if (key != null) request.header("Authorization", "Bearer " + key);
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonObject answer = parse(response.body());
        if (response.statusCode() != 200) {
            throw new RefusedException(response.statusCode(), answer == null ? "" : text(answer, "code"));
        }
        if (answer == null) throw new IOException("The answer is not JSON");
        return answer;
    }

    private static HttpClient newHttpClient() {
        // Redirects are not followed: the key must not travel to another address.
        return HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** Only https, except for a test server on this machine: the key is sent with every request. */
    static URI baseUri(String url) {
        URI uri = URI.create(url == null || url.isBlank() ? DEFAULT_URL : url.trim());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean local = "localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost());
        if (uri.getHost() == null || !(scheme.equals("https") || (scheme.equals("http") && local))) {
            throw new IllegalArgumentException("mcapi.url must start with https://");
        }
        return uri;
    }

    private static JsonObject parse(String body) {
        try {
            JsonElement element = new JsonParser().parse(body);
            return element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static JsonArray array(JsonObject object, String name) {
        JsonElement element = object.get(name);
        return element != null && element.isJsonArray() ? element.getAsJsonArray() : new JsonArray();
    }

    /** A text field, or "" when it is missing or something else. */
    public static String text(JsonObject object, String name) {
        JsonElement element = object.get(name);
        return element != null && element.isJsonPrimitive() ? element.getAsString() : "";
    }

    private Thread thread(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
