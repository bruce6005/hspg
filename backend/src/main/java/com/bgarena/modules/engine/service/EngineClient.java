package com.bgarena.modules.engine.service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.stereotype.Service;

import com.bgarena.config.ArenaProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** The only place that talks to the engine service. All game rules live behind it. */
@Service
public class EngineClient {
    /** The engine refused the request (illegal action, nothing to do). */
    public static class Refused extends RuntimeException {
        public Refused(String message) {
            super(message);
        }
    }

    /** The engine could not be reached or answered with an error. */
    public static class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3)).build();
    private static final Duration SHORT = Duration.ofSeconds(10);
    private final ObjectMapper json = new ObjectMapper();
    /** One or more engine processes. A game lives in the memory of the one that created it. */
    private final List<String> bases;
    private final AtomicInteger next = new AtomicInteger();

    public EngineClient(ArenaProperties props) {
        this.bases = Arrays.stream(props.engineUrl().split(",")).map(String::trim).filter(u -> !u.isEmpty())
                .map(u -> u.replaceAll("/+$", "")).toList();
        if (bases.isEmpty()) {
            throw new IllegalStateException("arena.engine-url is empty");
        }
    }

    public int engines() {
        return bases.size();
    }

    public JsonNode health() {
        return call(bases.get(0), "GET", "/health", null, SHORT);
    }

    /**
     * Starts a game on the next engine in turn. The id returned here is "<engine number>.<the
     * engine's own id>", so every later call for this game finds the same engine again without
     * the backend keeping a table of where games are.
     */
    public JsonNode create(long seed) {
        int i = Math.floorMod(next.getAndIncrement(), bases.size());
        JsonNode made = call(bases.get(i), "POST", "/games", "{\"seed\":" + seed + "}", SHORT);
        return json.createObjectNode().put("id", i + "." + made.get("id").asText());
    }

    /** Stateless work (replays) is spread over the engines too. */
    private String any() {
        return bases.get(Math.floorMod(next.getAndIncrement(), bases.size()));
    }

    public JsonNode status(String gameId) {
        return call("GET", "/games/" + gameId, null);
    }

    public JsonNode seat(String gameId, int seat) {
        return call("GET", "/games/" + gameId + "/seats/" + seat, null);
    }

    public JsonNode act(String gameId, int seat, int action) {
        return call("POST", "/games/" + gameId + "/seats/" + seat + "/action", "{\"action\":" + action + "}");
    }

    public JsonNode botTurn(String gameId, int seat) {
        return call("POST", "/games/" + gameId + "/seats/" + seat + "/bot-turn", "");
    }

    public JsonNode forceEnd(String gameId, int seat) {
        return call("POST", "/games/" + gameId + "/seats/" + seat + "/force-end", "");
    }

    public JsonNode log(String gameId) {
        return call("GET", "/games/" + gameId + "/log", null);
    }

    public void drop(String gameId) {
        call("DELETE", "/games/" + gameId, null);
    }

    /**
     * What the replay page shows for one seat of a finished game. seedAndLog is the stored
     * {"seed":..,"log":..} text. The engine re-runs the whole game, so this may take seconds.
     */
    public JsonNode replaySeat(String seedAndLog, int seat) {
        return call(any(), "POST", "/replay/seats/" + seat, seedAndLog, Duration.ofSeconds(60));
    }

    /** Per turn and seat: board strength, opponent, result, tier, health, running bonuses. */
    public JsonNode summary(String seedAndLog) {
        return call(any(), "POST", "/replay/summary", seedAndLog, Duration.ofSeconds(60));
    }

    /** For calls about one game: path starts with "/games/<engine number>.<id>". */
    private JsonNode call(String method, String path, String body) {
        int dot = path.indexOf('.');
        int engine = Integer.parseInt(path.substring("/games/".length(), dot));
        return call(bases.get(engine), method, "/games/" + path.substring(dot + 1), body, SHORT);
    }

    private JsonNode call(String base, String method, String path, String body, Duration timeout) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout);
        if (body == null) {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body));
        }
        try {
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 409) {
                JsonNode n = json.readTree(r.body());
                throw new Refused(n.path("detail").asText("refused"));
            }
            if (r.statusCode() / 100 != 2) {
                throw new Unavailable("engine answered " + r.statusCode() + " for " + method + " " + path, null);
            }
            return json.readTree(r.body());
        } catch (IOException e) {
            throw new Unavailable("engine unreachable at " + base, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("interrupted", e);
        }
    }
}
