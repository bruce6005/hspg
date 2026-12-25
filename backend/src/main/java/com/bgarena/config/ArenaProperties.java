package com.bgarena.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "arena")
public record ArenaProperties(
        String engineUrl,
        int turnSeconds,
        int maxActionsPerTurn,
        int maxRejectedPerTurn,
        int rankedMinBots,
        int rankedMaxWaitSeconds,
        long lobbyWaitMs,
        int pingSeconds,
        String botKeys,
        /** People who know this may make an account on the website. Empty: registration is closed. */
        String inviteCode) {
}
