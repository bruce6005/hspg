package com.bgarena.modules.match.service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.bgarena.config.ArenaProperties;
import com.bgarena.modules.engine.service.EngineClient;
import com.bgarena.modules.record.service.RecordService;
import com.bgarena.modules.room.model.RoomSettings;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * One eight-seat game. Runs on its own thread: it is the only thing that changes this game, so
 * there is no locking here. Connections only put events on the queue.
 *
 * A round (the hero pick, then each recruit turn) is simultaneous: every seat acts on its own
 * until it ends its turn, the engine resolves combat when the last one has, and the turn number
 * moves on. Each round has one deadline shared by all seats.
 *
 * In a ranked game one bot plays several seats over its one connection. Its states are numbered together,
 * over all its games, so the seq an action quotes also says which seat it is for.
 */
public class Table implements Runnable {
    private static final Logger log = LoggerFactory.getLogger(Table.class);
    private static final JsonNodeFactory J = JsonNodeFactory.instance;
    public static final int SEATS = 8;

    /** Something a connection wants the table to know. */
    public sealed interface Event permits ActionEvent, ReconnectEvent {
    }

    public record ActionEvent(String bot, long seq, int action) implements Event {
    }

    public record ReconnectEvent(String bot) implements Event {
    }

    /**
     * Where the game is played and how. room and settings are null outside a room. oneOfMany: only
     * the record is written when it ends; its summary is computed when somebody looks at it.
     */
    public record Rules(String room, RoomSettings settings, int turnSeconds, boolean oneOfMany) {
        static Rules standard(ArenaProperties props) {
            return new Rules(null, null, props.turnSeconds(), false);
        }

        String engineConfig() {
            return settings == null ? null : settings.engineConfig();
        }
    }

    static final class Seat {
        final int index;
        final String bot; // null: built-in bot
        long seq; // number of the last state sent; an action must quote it
        boolean dirty = true; // the bot has not seen the current state yet
        boolean botThisRound; // absent when the round began: the built-in bot plays this round
        volatile boolean finished; // game_over already delivered
        int actions;
        int rejected;
        int timeouts;
        int takenOverRounds;

        Seat(int index, String bot) {
            this.index = index;
            this.bot = bot;
        }
    }

    private final String tableId;
    private final String mode;
    private final long seed;
    private final Seat[] seats = new Seat[SEATS];
    private final BlockingQueue<Event> events = new LinkedBlockingQueue<>();
    private final EngineClient engine;
    private final Lobby lobby;
    private final RecordService records;
    private final ArenaProperties props;
    private final Rules rules;
    private final int turnSeconds;
    private final Instant startedAt = Instant.now();
    private volatile int turn; // for the lobby page
    private String gameId;
    private boolean saved;
    private long deadline;
    private Seat fresh; // the seat that has just acted, while freshState is still what it is to be sent next
    private byte[] freshState;

    public Table(String tableId, String mode, long seed, List<String> botsBySeat, EngineClient engine, Lobby lobby,
            RecordService records, ArenaProperties props, Rules rules) {
        this.rules = rules;
        this.tableId = tableId;
        this.mode = mode;
        this.seed = seed;
        this.engine = engine;
        this.lobby = lobby;
        this.records = records;
        this.props = props;
        // The seats of one bot are asked one after another, so it gets its time once per seat.
        int perBot = 1;
        for (String b : botsBySeat) {
            perBot = b == null ? perBot : Math.max(perBot, Collections.frequency(botsBySeat, b));
        }
        this.turnSeconds = rules.turnSeconds() * perBot;
        for (int i = 0; i < SEATS; i++) {
            seats[i] = new Seat(i, botsBySeat.get(i));
        }
    }

    public String id() { return tableId; }

    public String room() { return rules.room(); }

    public long startedAt() { return startedAt.toEpochMilli(); }

    public Lobby.TableView view() {
        return new Lobby.TableView(tableId, mode, rules.room(),
                rules.settings() == null ? "mixed".equals(mode) : rules.settings().mixed(),
                List.copyOf(seatsByBot().keySet()), turn, startedAt.toEpochMilli());
    }

    public void offer(Event e) { events.add(e); }

    /** Whether this bot still plays at least one seat here. */
    public boolean hasSeat(String bot) {
        for (Seat s : seats) {
            if (bot.equals(s.bot) && !s.finished) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void run() {
        try {
            play();
        } catch (EngineClient.Unavailable e) {
            log.error("table {} aborted: {}", tableId, e.getMessage());
            abort("the game engine is unavailable; this game was abandoned");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            abort("the server is shutting down");
        } catch (RuntimeException e) {
            log.error("table {} crashed", tableId, e);
            abort("internal error; this game was abandoned");
        } finally {
            if (gameId != null) {
                try {
                    engine.drop(gameId);
                } catch (RuntimeException ignored) {
                    // the engine keeps the game until it restarts; nothing else depends on it
                }
            }
            lobby.tableClosed(this, saved);
        }
    }

    private void play() throws InterruptedException {
        gameId = engine.create(seed, rules.engineConfig()).get("id").asText();
        log.info("table {} started: mode={} seed={} seats={}", tableId, mode, seed, seatNames());
        for (List<Seat> own : seatsByBot().values()) {
            ObjectNode m = msg("game_start");
            m.put("seat", own.get(0).index).put("mode", mode).put("seed", seed).put("turn_seconds", turnSeconds);
            ArrayNode mine = m.putArray("your_seats");
            own.forEach(s -> mine.add(s.index));
            m.set("seats", seatNames());
            if (rules.room() != null) {
                m.put("room", rules.room()).set("settings", rules.settings().json());
            }
            send(own.get(0), m);
        }

        int round = -1;
        JsonNode st = engine.status(gameId); // from here on every call that changes the game brings the new one
        while (true) {
            announceFinished(st);
            if (st.get("over").asBoolean()) {
                finish(st);
                return;
            }
            int turn = st.get("turn").asInt();
            if (turn != round) {
                round = turn;
                this.turn = turn;
                deadline = System.currentTimeMillis() + turnSeconds * 1000L;
                for (Seat s : seats) {
                    s.actions = 0;
                    s.rejected = 0;
                    s.dirty = true;
                    s.botThisRound = s.bot != null && !s.finished && !connected(s);
                    if (s.botThisRound && needs(st, s)) {
                        s.takenOverRounds++;
                    }
                }
            }

            JsonNode moved = null;
            for (Seat s : seats) {
                if (needs(st, s) && (s.bot == null || s.botThisRound)) {
                    moved = engine.botTurn(gameId, s.index);
                }
            }
            if (moved != null) {
                st = moved;
                fresh = null; // the others have moved since
                continue;
            }

            for (Seat s : humans()) {
                if (s.dirty && needs(st, s) && connected(s)) {
                    sendState(s);
                }
            }
            fresh = null;

            long wait = deadline - System.currentTimeMillis();
            if (wait <= 0) {
                JsonNode forced = st;
                for (Seat s : humans()) {
                    if (needs(st, s)) {
                        forced = engine.forceEnd(gameId, s.index);
                        s.timeouts++;
                        send(s, msg("turn_forced").put("seat", s.index).put("turn", turn).put("reason", "time limit reached"));
                    }
                }
                st = forced;
                continue;
            }
            Event e = events.poll(Math.min(wait, 1000), TimeUnit.MILLISECONDS);
            if (e instanceof ActionEvent a) {
                st = onAction(a, st, turn);
            } else if (e instanceof ReconnectEvent r) {
                for (Seat s : seats) {
                    s.dirty |= r.bot().equals(s.bot);
                }
            } else {
                st = engine.status(gameId); // nobody acted for a second: is the engine still there?
            }
        }
    }

    /** Returns the status of the game after it. */
    private JsonNode onAction(ActionEvent a, JsonNode st, int turn) {
        Seat s = null;
        List<String> open = new ArrayList<>(); // the states this bot could answer now
        for (Seat own : seatsByBot().getOrDefault(a.bot(), List.of())) {
            if (needs(st, own) && !own.botThisRound) {
                open.add(String.valueOf(own.seq));
                s = own.seq == a.seq() ? own : s;
            }
        }
        if (s == null) {
            String why = open.isEmpty() ? "it is not your move right now"
                    : "stale: this answers state " + a.seq() + " but the current state is " + String.join(" or ", open);
            Conn c = lobby.conn(a.bot());
            if (c != null) {
                c.send(msg("rejected").put("seq", a.seq()).put("reason", why));
            }
            return st;
        }
        EngineClient.Acted acted;
        try {
            acted = engine.act(gameId, s.index, a.action());
        } catch (EngineClient.Refused refused) {
            s.rejected++;
            send(s, msg("rejected").put("seq", a.seq()).put("reason", refused.getMessage()));
            if (s.rejected >= props.maxRejectedPerTurn()) {
                st = engine.forceEnd(gameId, s.index);
                send(s, msg("turn_forced").put("seat", s.index).put("turn", turn).put("reason", "too many rejected actions"));
            }
            return st;
        }
        s.actions++;
        s.dirty = true;
        if (s.actions >= props.maxActionsPerTurn()) {
            JsonNode forced = engine.forceEnd(gameId, s.index);
            send(s, msg("turn_forced").put("seat", s.index).put("turn", turn).put("reason", "action limit reached"));
            return forced;
        }
        fresh = s;
        freshState = acted.state();
        return acted.status();
    }

    private void sendState(Seat s) {
        byte[] state = s == fresh ? freshState : engine.state(gameId, s.index);
        if (state == null) {
            return;
        }
        s.seq = lobby.nextSeq(s.bot, this, s.seq);
        byte[] head = msg("state").put("seat", s.index).put("seq", s.seq)
                .put("seconds_left", Math.max(0, (deadline - System.currentTimeMillis()) / 1000.0)).toString()
                .getBytes(StandardCharsets.UTF_8);
        // Both are JSON objects: the fields of the state (turn, phase, legal, view) follow those of the head.
        byte[] message = Arrays.copyOf(head, head.length + state.length - 1);
        message[head.length - 1] = ',';
        System.arraycopy(state, 1, message, head.length, state.length - 1);
        Conn c = lobby.conn(s.bot);
        if (c != null && c.send(message)) {
            s.dirty = false;
        }
    }

    /** Tells each bot its placement as soon as it is known, and frees it to queue again. */
    private void announceFinished(JsonNode st) {
        for (Seat s : humans()) {
            int place = st.get("placements").get(s.index).asInt();
            if (!s.finished && place != 0) {
                s.finished = true;
                if (!hasSeat(s.bot)) { // the bot's last seat: now its whole result is known
                    lobby.release(s.bot, this); // first, or its next "ready" may come too early
                    send(s, result(s.bot, st));
                }
            }
        }
    }

    private ObjectNode result(String bot, JsonNode st) {
        ObjectNode m = msg("game_over").put("turn", st.get("turn").asInt());
        List<Seat> own = seatsByBot().get(bot);
        if (own.size() == 1) {
            return m.put("placement", st.get("placements").get(own.get(0).index).asInt());
        }
        int sum = 0;
        ArrayNode places = m.putArray("placements");
        for (Seat s : own) {
            int p = st.get("placements").get(s.index).asInt();
            places.add(p);
            sum += p;
        }
        double average = (double) sum / own.size();
        double middle = (SEATS + 1) / 2.0; // both sides average this when they are equal
        // placement too: bots written for one seat read that field
        m.put("average", average).put("placement", average);
        return m.put("result", average < middle ? "win" : average > middle ? "loss" : "draw");
    }

    private void finish(JsonNode st) {
        JsonNode full = engine.log(gameId);
        List<RecordService.SeatResult> results = new ArrayList<>();
        for (Seat s : seats) {
            JsonNode hero = engine.seat(gameId, s.index).path("view").path("me").path("hero");
            results.add(new RecordService.SeatResult(s.index, s.bot, st.get("placements").get(s.index).asInt(),
                    hero.path("name").asText(null), hero.path("name_zh").asText(null), s.timeouts, s.takenOverRounds));
        }
        long id = records.save(tableId, mode, seed, startedAt, Instant.now(), st.get("turn").asInt(),
                full.get("log").toString(), rules.room(), rules.engineConfig(), results);
        log.info("table {} finished: record={} turns={} placements={}", tableId, id, st.get("turn").asInt(),
                st.get("placements"));
        saved = true;
        if (rules.oneOfMany()) {
            return;
        }
        try {
            records.summary(id); // computed now so the statistics page does not have to wait for it
        } catch (RuntimeException e) {
            log.warn("table {}: summary of record {} not computed yet: {}", tableId, id, e.getMessage());
        }
    }

    private void abort(String reason) {
        seatsByBot().forEach((bot, own) -> {
            if (hasSeat(bot)) {
                own.forEach(s -> s.finished = true);
                lobby.release(bot, this);
                send(own.get(0), msg("game_aborted").put("reason", reason));
            }
        });
    }

    private static boolean needs(JsonNode st, Seat s) {
        return !s.finished && st.get("needs").get(s.index).asBoolean();
    }

    private List<Seat> humans() {
        List<Seat> out = new ArrayList<>();
        for (Seat s : seats) {
            if (s.bot != null) {
                out.add(s);
            }
        }
        return out;
    }

    private Map<String, List<Seat>> seatsByBot() {
        Map<String, List<Seat>> out = new LinkedHashMap<>();
        for (Seat s : humans()) {
            out.computeIfAbsent(s.bot, b -> new ArrayList<>()).add(s);
        }
        return out;
    }

    private ArrayNode seatNames() {
        ArrayNode arr = J.arrayNode();
        for (Seat s : seats) {
            arr.add(s.bot == null ? "(built-in)" : s.bot);
        }
        return arr;
    }

    private boolean connected(Seat s) {
        Conn c = lobby.conn(s.bot);
        return c != null && c.isOpen();
    }

    private boolean send(Seat s, ObjectNode m) {
        Conn c = lobby.conn(s.bot);
        return c != null && c.send(m);
    }

    private ObjectNode msg(String type) {
        return J.objectNode().put("type", type).put("game", tableId);
    }
}
