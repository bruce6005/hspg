package com.bgarena.support;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * Stands in for the engine service over real HTTP, so the backend's own client code is tested too.
 * The game it runs is tiny and has no randomness: eight seats, rounds 0 to LAST_TURN, and a seat
 * may "Buy(0)" (action 1) any number of times before "EndTurn" (action 0). Any other action is
 * refused. When the last round ends, seat n finishes in place n + 1.
 */
public final class FakeEngine {
    public static final int LAST_TURN = 2;
    private static final Pattern SEAT = Pattern.compile("/games/([^/]+)/seats/(\\d)(/[a-z-]+)?");
    private static final Pattern GAME = Pattern.compile("/games/([^/]+)(/log)?");

    private static final class Game {
        int turn;
        boolean over;
        final boolean[] ended = new boolean[8];
        final int[] placements = new int[8];
        final List<int[]> log = new ArrayList<>();
    }

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Game> games = new ConcurrentHashMap<>();
    private final Map<String, List<int[]>> logs = new ConcurrentHashMap<>();
    private final Map<String, String> configs = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger();
    private final HttpServer server;

    private FakeEngine() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "fake-engine");
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/", this::handle);
        server.start();
    }

    public static FakeEngine start() {
        try {
            return new FakeEngine();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Every [seat, action] this engine accepted for the newest game, in order. */
    public List<int[]> logOf(String gameId) {
        return List.copyOf(logs.getOrDefault(gameId, List.of()));
    }

    /** The simulator settings a game was made with, as JSON; "null" for the defaults. */
    public String configOf(String gameId) {
        return configs.get(gameId);
    }

    /** Ids of the games created so far, newest last. */
    public List<String> gameIds() {
        return logs.keySet().stream().sorted((a, b) -> Integer.compare(Integer.parseInt(a.substring(1)),
                Integer.parseInt(b.substring(1)))).toList();
    }

    private synchronized void handle(HttpExchange x) throws IOException {
        try {
            String method = x.getRequestMethod();
            String path = x.getRequestURI().getPath();
            String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (path.equals("/health")) {
                reply(x, 200, json.createObjectNode().put("engine", "fake-1"));
            } else if (path.equals("/games") && method.equals("POST")) {
                String id = "g" + ids.incrementAndGet();
                Game g = new Game();
                games.put(id, g);
                configs.put(id, json.readTree(body).path("config").toString());
                logs.put(id, g.log);
                reply(x, 200, json.createObjectNode().put("id", id));
            } else if (path.equals("/replay/summary")) {
                ObjectNode n = json.createObjectNode().put("rules", "fake-1").put("over", true);
                n.putArray("turns");
                reply(x, 200, n);
            } else {
                Matcher seat = SEAT.matcher(path);
                Matcher game = GAME.matcher(path);
                if (seat.matches()) {
                    seat(x, method, games.get(seat.group(1)), Integer.parseInt(seat.group(2)), seat.group(3), body);
                } else if (game.matches()) {
                    game(x, method, game.group(1), game.group(2) != null);
                } else {
                    reply(x, 404, json.createObjectNode().put("detail", "no such path"));
                }
            }
        } catch (RuntimeException e) {
            reply(x, 500, json.createObjectNode().put("detail", String.valueOf(e)));
        }
    }

    private void game(HttpExchange x, String method, String id, boolean wantsLog) throws IOException {
        Game g = games.get(id);
        if (g == null) {
            reply(x, 404, json.createObjectNode().put("detail", "no such game"));
        } else if (method.equals("DELETE")) {
            games.remove(id);
            reply(x, 200, json.createObjectNode().put("ok", true));
        } else if (wantsLog) {
            ObjectNode n = json.createObjectNode();
            ArrayNode log = n.putArray("log");
            for (int[] e : g.log) {
                log.addArray().add(e[0]).add(e[1]);
            }
            reply(x, 200, n);
        } else {
            reply(x, 200, status(g));
        }
    }

    private ObjectNode status(Game g) {
        ObjectNode n = json.createObjectNode().put("over", g.over).put("turn", g.turn);
        ArrayNode placements = n.putArray("placements");
        ArrayNode needs = n.putArray("needs");
        for (int s = 0; s < 8; s++) {
            placements.add(g.placements[s]);
            needs.add(!g.over && !g.ended[s]);
        }
        return n;
    }

    /** What a bot is sent for this seat: turn, phase, legal, view. */
    private ObjectNode state(Game g, int s) {
        String phase = g.turn == 0 ? "hero_select" : "recruit";
        ObjectNode n = json.createObjectNode().put("turn", g.turn).put("phase", phase);
        ArrayNode legal = n.putArray("legal");
        legal.addObject().put("id", 0).put("name", "EndTurn");
        legal.addObject().put("id", 1).put("name", "Buy(0)");
        ObjectNode view = n.putObject("view").put("phase", phase);
        view.putObject("me").put("gold", 3).putObject("hero").put("name", "Hero " + s).put("name_zh", "英雄" + s);
        return n;
    }

    private void seat(HttpExchange x, String method, Game g, int s, String verb, String body) throws IOException {
        if (g == null) {
            reply(x, 404, json.createObjectNode().put("detail", "no such game"));
            return;
        }
        boolean needs = !g.over && !g.ended[s];
        if (verb == null) {
            reply(x, 200, state(g, s).put("needs_action", needs));
            return;
        }
        if (verb.equals("/state")) {
            reply(x, needs ? 200 : 204, needs ? state(g, s) : null);
            return;
        }
        if (!needs) {
            reply(x, 409, json.createObjectNode().put("detail", "this seat has nothing to do"));
            return;
        }
        int action = verb.equals("/action") ? json.readTree(body).path("action").asInt(-1) : 0;
        if (action != 0 && action != 1) {
            reply(x, 409, json.createObjectNode().put("detail", "unknown action id"));
            return;
        }
        g.log.add(new int[] { s, action });
        if (action == 0) {
            g.ended[s] = true;
            boolean all = true;
            for (boolean e : g.ended) {
                all &= e;
            }
            if (all) {
                java.util.Arrays.fill(g.ended, false);
                if (g.turn == LAST_TURN) {
                    g.over = true;
                    for (int i = 0; i < 8; i++) {
                        g.placements[i] = i + 1;
                    }
                } else {
                    g.turn++;
                }
            }
        }
        ObjectNode after = status(g);
        if (verb.equals("/action") && !g.over && !g.ended[s]) {
            after.set("state", state(g, s)); // the last field, as the real engine does it
        }
        reply(x, 200, after);
    }

    private void reply(HttpExchange x, int status, ObjectNode body) throws IOException {
        if (body == null) {
            x.sendResponseHeaders(status, -1);
            x.close();
            return;
        }
        byte[] bytes = json.writeValueAsBytes(body);
        x.getResponseHeaders().set("Content-Type", "application/json");
        x.sendResponseHeaders(status, bytes.length);
        try (var out = x.getResponseBody()) {
            out.write(bytes);
        }
    }
}
