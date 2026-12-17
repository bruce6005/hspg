package com.bgarena.modules.record.dto;

import java.time.Instant;
import java.util.List;

public final class Dtos {
    private Dtos() {
    }

    public record LeaderboardRow(String bot, int games, double avgPlacement, double medianPlacement, double firstRate,
            double top4Rate, int timeouts, int takenOverRounds) {
    }

    public record SeatRow(int seat, String bot, int placement, String hero, String heroZh, int timeouts,
            int takenOverRounds) {
    }

    public record GameRow(long id, String tableId, String mode, long seed, Instant startedAt, Instant endedAt,
            double seconds, int turns, int botSeats, List<SeatRow> seats) {
    }
}
