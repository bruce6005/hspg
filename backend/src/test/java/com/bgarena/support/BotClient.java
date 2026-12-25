package com.bgarena.support;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** A bot as the server sees one: a WebSocket client that sends JSON and waits for answers. */
public final class BotClient implements WebSocket.Listener, AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long WAIT_SECONDS = 10;

    private final BlockingQueue<JsonNode> inbox = new LinkedBlockingQueue<>();
    private final List<String> seen = new ArrayList<>();
    private final CompletableFuture<Integer> closed = new CompletableFuture<>();
    private final StringBuilder part = new StringBuilder();
    private WebSocket ws;

    public static BotClient connect(int port) {
        BotClient c = new BotClient();
        c.ws = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(URI.create("ws://127.0.0.1:" + port + "/play"), c).join();
        return c;
    }

    /** Connects and says hello; returns after the welcome. */
    public static BotClient hello(int port, String key) {
        BotClient c = connect(port);
        c.send("hello", "key", key);
        c.next("welcome");
        return c;
    }

    /** Sends {"type": type, k1: v1, ...}. Values are strings, ints or longs. */
    public void send(String type, Object... keysAndValues) {
        ObjectNode n = JSON.createObjectNode().put("type", type);
        for (int i = 0; i < keysAndValues.length; i += 2) {
            n.set((String) keysAndValues[i], JSON.valueToTree(keysAndValues[i + 1]));
        }
        raw(n.toString());
    }

    public void raw(String text) {
        ws.sendText(text, true).join();
    }

    /** The next message, which must be of this type. Heartbeats are skipped. */
    public JsonNode next(String type) {
        JsonNode m = next();
        if (!type.equals(m.path("type").asText())) {
            throw new AssertionError("expected '" + type + "' but got " + m + "; received so far: " + seen);
        }
        return m;
    }

    public JsonNode next() {
        try {
            while (true) {
                JsonNode m = inbox.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                if (m == null) {
                    throw new AssertionError("no message for " + WAIT_SECONDS + " s; received so far: " + seen);
                }
                if (!"ping".equals(m.path("type").asText())) {
                    return m;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    /** True when nothing but heartbeats arrives for this long. */
    public boolean quietFor(long millis) throws InterruptedException {
        long end = System.currentTimeMillis() + millis;
        while (System.currentTimeMillis() < end) {
            JsonNode m = inbox.poll(Math.max(1, end - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
            if (m != null && !"ping".equals(m.path("type").asText())) {
                return false;
            }
        }
        return true;
    }

    /** The close code the server used; fails when the connection stays open. */
    public int closeCode() {
        try {
            return closed.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("the server did not close the connection; received so far: " + seen, e);
        }
    }

    public boolean isOpen() {
        return !closed.isDone() && !ws.isInputClosed();
    }

    @Override
    public void close() {
        if (!closed.isDone()) {
            ws.sendClose(WebSocket.NORMAL_CLOSURE, "").exceptionally(e -> null);
        }
    }

    @Override
    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
        part.append(data);
        if (last) {
            String text = part.toString();
            part.setLength(0);
            synchronized (seen) {
                seen.add(text.length() > 200 ? text.substring(0, 200) + "..." : text);
            }
            try {
                inbox.add(JSON.readTree(text));
            } catch (Exception e) {
                inbox.add(JSON.createObjectNode().put("type", "(not json)").put("text", text));
            }
        }
        webSocket.request(1);
        return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
        closed.complete(statusCode);
        return null;
    }

    @Override
    public void onError(WebSocket webSocket, Throwable error) {
        closed.complete(-1);
    }
}
