package com.bgarena.modules.record.controller;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.bgarena.modules.engine.service.EngineClient;
import com.bgarena.modules.match.service.Lobby;
import com.bgarena.modules.record.dto.Dtos.BotGame;
import com.bgarena.modules.record.dto.Dtos.DuelRow;
import com.bgarena.modules.record.dto.Dtos.GameRow;
import com.bgarena.modules.record.dto.Dtos.LeaderboardRow;
import com.bgarena.modules.record.service.RecordService;

/** Read-only results. Nothing here needs a key. */
@RestController
@RequestMapping("/api")
public class RecordController {
    private final RecordService records;
    private final Lobby lobby;
    private final EngineClient engine;
    /** Finished games never change, so a replay is built once and kept while there is room. */
    private final Map<String, String> replays = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > 24;
        }
    });

    public RecordController(RecordService records, Lobby lobby, EngineClient engine) {
        this.records = records;
        this.lobby = lobby;
        this.engine = engine;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("connectedBots", lobby.connectedCount());
        m.put("waitingBots", lobby.waitingCount());
        m.put("liveTables", lobby.liveTables());
        try {
            m.put("engineVersion", engine.health().path("engine").asText());
            m.put("engine", "up");
        } catch (RuntimeException e) {
            m.put("engine", "down");
        }
        return m;
    }

    /** Head-to-head results of the four-seats-each games. */
    @GetMapping("/duels")
    public List<DuelRow> duels() {
        return records.duels();
    }

    /** minBots=1 counts practice games too; the default counts only games with two or more bots. Never duels. */
    @GetMapping("/leaderboard")
    public List<LeaderboardRow> leaderboard(@RequestParam(name = "minBots", defaultValue = "2") int minBots) {
        return records.leaderboard(minBots);
    }

    @GetMapping("/games")
    public List<GameRow> games(@RequestParam(name = "limit", defaultValue = "50") int limit) {
        return records.recent(limit);
    }

    @GetMapping("/games/{id}")
    public ResponseEntity<GameRow> game(@PathVariable("id") long id) {
        return ResponseEntity.of(records.game(id));
    }

    @GetMapping(value = "/games/{id}/log", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> log(@PathVariable("id") long id) {
        return ResponseEntity.of(records.actionLog(id));
    }

    /** Per turn and seat: board strength, opponent, result, tier, health and running bonuses. */
    @GetMapping(value = "/games/{id}/summary", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> summary(@PathVariable("id") long id) {
        try {
            return ResponseEntity.of(records.summary(id));
        } catch (EngineClient.Unavailable e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("{\"error\":\"the game engine is unavailable\"}");
        }
    }

    /** One bot's recent games with their per-turn summaries; the statistics page adds them up. */
    @GetMapping("/bots/{bot}/games")
    public List<BotGame> botGames(@PathVariable("bot") String bot,
            @RequestParam(name = "limit", defaultValue = "30") int limit) {
        return records.botGames(bot, limit);
    }

    /** Every decision of one seat with the cards around it, and each of its combats frame by frame. */
    @GetMapping(value = "/games/{id}/replay", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> replay(@PathVariable("id") long id,
            @RequestParam(name = "seat", defaultValue = "0") int seat) {
        if (seat < 0 || seat > 7) {
            return ResponseEntity.badRequest().body("{\"error\":\"seat must be 0 to 7\"}");
        }
        String key = id + ":" + seat;
        String cached = replays.get(key);
        if (cached != null) {
            return ResponseEntity.ok(cached);
        }
        Optional<String> log = records.actionLog(id);
        if (log.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        try {
            String body = engine.replaySeat(log.get(), seat).toString();
            replays.put(key, body);
            return ResponseEntity.ok(body);
        } catch (EngineClient.Refused e) {
            // The stored log was made by another rules version and no longer replays.
            return ResponseEntity.status(HttpStatus.CONFLICT).body("{\"error\":\"this game cannot be replayed with the current rules version\"}");
        } catch (EngineClient.Unavailable e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("{\"error\":\"the game engine is unavailable\"}");
        }
    }
}
