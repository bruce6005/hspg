package com.bgarena.modules.record.dto;

import java.time.Instant;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonRawValue;

public final class Dtos {
    private Dtos() {
    }

    public record LeaderboardRow(String bot, int games, double avgPlacement, double medianPlacement, double firstRate,
            double top4Rate, int timeouts, int takenOverRounds) {
    }

    public record SeatRow(int seat, String bot, int placement, String hero, String heroZh, int timeouts,
            int takenOverRounds) {
    }

    /**
     * One game from one bot's side, for the statistics page. summary is the engine's per-turn
     * JSON as stored; null when it has not been computed yet.
     */
    public record BotGame(long id, String mode, Instant endedAt, int turns, int botSeats, int seat, int placement,
            String hero, String heroZh, @JsonRawValue String summary) {
    }

    public record GameRow(long id, String tableId, String mode, long seed, Instant startedAt, Instant endedAt,
            double seconds, int turns, int botSeats, List<SeatRow> seats) {
    }
}
