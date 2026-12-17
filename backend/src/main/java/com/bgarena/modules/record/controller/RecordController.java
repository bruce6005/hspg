package com.bgarena.modules.record.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.bgarena.modules.engine.service.EngineClient;
import com.bgarena.modules.match.service.Lobby;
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

    /** minBots=1 counts practice games too; the default counts only games with two or more bots. */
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
}
