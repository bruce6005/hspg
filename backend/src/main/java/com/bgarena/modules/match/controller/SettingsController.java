package com.bgarena.modules.match.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.bgarena.config.ArenaProperties;

/** The settings this server is running with, for the console page. Never the keys or the invite code. */
@RestController
@RequestMapping("/api")
public class SettingsController {
    private final ArenaProperties props;

    public SettingsController(ArenaProperties props) {
        this.props = props;
    }

    @GetMapping("/settings")
    public Map<String, Object> settings() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("turnSeconds", props.turnSeconds());
        m.put("maxActionsPerTurn", props.maxActionsPerTurn());
        m.put("maxRejectedPerTurn", props.maxRejectedPerTurn());
        m.put("rankedMinBots", props.rankedMinBots());
        m.put("lobbyWaitMs", props.lobbyWaitMs());
        m.put("rankedMaxWaitSeconds", props.rankedMaxWaitSeconds());
        m.put("pingSeconds", props.pingSeconds());
        m.put("registrationOpen", props.inviteCode() != null && !props.inviteCode().isBlank());
        m.put("openJoin", props.openJoin());
        return m;
    }
}
