package com.bgarena.modules.record.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.bgarena.modules.auth.model.Bot;
import com.bgarena.modules.auth.repository.BotRepository;
import com.bgarena.modules.engine.service.EngineClient;
import com.bgarena.modules.record.dto.Dtos.BotGame;
import com.bgarena.modules.record.dto.Dtos.DuelRow;
import com.bgarena.modules.record.dto.Dtos.GameRow;
import com.bgarena.modules.record.dto.Dtos.LeaderboardRow;
import com.bgarena.modules.record.dto.Dtos.SeatRow;
import com.bgarena.modules.record.model.GameRecord;
import com.bgarena.modules.record.model.SeatRecord;
import com.bgarena.modules.record.repository.GameRecordRepository;
import com.bgarena.modules.record.repository.SeatRecordRepository;

@Service
public class RecordService {
    public record SeatResult(int seat, String bot, int placement, String hero, String heroZh, int timeouts,
            int takenOverRounds) {
    }

    /** Stored instead of a summary when the game was played under rules the engine no longer has. */
    static final String NOT_REPLAYABLE = "{\"error\":\"rules\"}";
    /** Summaries still missing are computed at most this many per request; each takes about a second. */
    private static final int COMPUTE_PER_REQUEST = 5;

    private final GameRecordRepository games;
    private final SeatRecordRepository seats;
    private final EngineClient engine;
    private final BotRepository bots;

    public RecordService(GameRecordRepository games, SeatRecordRepository seats, EngineClient engine,
            BotRepository bots) {
        this.bots = bots;
        this.games = games;
        this.seats = seats;
        this.engine = engine;
    }

    /**
     * The per-turn summary of a game. The engine re-runs the game the first time; the answer is
     * stored. Not transactional on purpose: the engine call must not hold a database transaction.
     */
    public Optional<String> summary(long id) {
        return games.findById(id).map(this::summaryOf);
    }

    private String summaryOf(GameRecord g) {
        if (g.getSummary() != null) {
            return g.getSummary();
        }
        String body;
        try {
            body = engine.summary(seedAndLog(g)).toString();
        } catch (EngineClient.Refused e) {
            body = NOT_REPLAYABLE;
        }
        games.setSummary(g.getId(), body);
        return body;
    }

    /** A bot's most recent games with their summaries, newest first. */
    public List<BotGame> botGames(String bot, int limit) {
        List<BotGame> out = new ArrayList<>();
        int budget = COMPUTE_PER_REQUEST;
        for (SeatRecord s : seats.findByBotNewestFirst(bot, PageRequest.of(0, Math.max(1, Math.min(limit, 100))))) {
            GameRecord g = s.getGame();
            String summary = g.getSummary();
            if (summary == null && budget > 0) {
                budget--;
                try {
                    summary = summaryOf(g);
                } catch (EngineClient.Unavailable e) {
                    budget = 0; // show what is stored; the rest is filled in on a later visit
                }
            }
            out.add(new BotGame(g.getId(), g.getMode(), g.getEndedAt(), g.getTurns(), g.getBotSeats(), s.getSeat(),
                    s.getPlacement(), s.getHero(), s.getHeroZh(), summary));
        }
        return out;
    }

    private static String seedAndLog(GameRecord g) {
        return "{\"seed\":" + g.getSeed() + ",\"log\":" + g.getActionLog() + "}";
    }

    @Transactional
    public long save(String tableId, String mode, long seed, Instant startedAt, Instant endedAt, int turns,
            String actionLog, List<SeatResult> results) {
        int botSeats = (int) results.stream().filter(r -> r.bot() != null).count();
        GameRecord g = new GameRecord(tableId, mode, seed, startedAt, endedAt, turns, botSeats, actionLog);
        Map<String, Bot> byName = new HashMap<>();
        for (Bot b : bots.findByNameIn(results.stream().map(SeatResult::bot).filter(n -> n != null).toList())) {
            byName.put(b.getName(), b);
        }
        for (SeatResult r : results) {
            g.getSeats().add(new SeatRecord(g, r.seat(), byName.get(r.bot()), r.placement(), r.hero(), r.heroZh(), r.timeouts(),
                    r.takenOverRounds()));
        }
        return games.save(g).getId();
    }

    /** One row per bot over the games that had at least minBots connected bots. */
    @Transactional(readOnly = true)
    public List<LeaderboardRow> leaderboard(int minBots) {
        Map<String, List<Integer>> places = new TreeMap<>();
        Map<String, int[]> faults = new TreeMap<>();
        for (SeatRecord s : seats.findBotSeats(minBots)) {
            places.computeIfAbsent(s.getBotName(), k -> new ArrayList<>()).add(s.getPlacement());
            int[] f = faults.computeIfAbsent(s.getBotName(), k -> new int[2]);
            f[0] += s.getTimeouts();
            f[1] += s.getTakenOverRounds();
        }
        List<LeaderboardRow> rows = new ArrayList<>();
        places.forEach((bot, list) -> rows.add(row(bot, list, faults.get(bot)[0], faults.get(bot)[1])));
        rows.sort(Comparator.comparingDouble(LeaderboardRow::avgPlacement));
        return rows;
    }

    /** One row per pair of bots that met in a duel, most games first. */
    @Transactional(readOnly = true)
    public List<DuelRow> duels() {
        Map<Long, TreeMap<String, List<Integer>>> byGame = new TreeMap<>();
        for (SeatRecord s : seats.findDuelSeats()) {
            byGame.computeIfAbsent(s.getGame().getId(), k -> new TreeMap<>())
                    .computeIfAbsent(s.getBotName(), k -> new ArrayList<>()).add(s.getPlacement());
        }
        Map<List<String>, List<TreeMap<String, List<Integer>>>> byPair = new HashMap<>();
        byGame.values().forEach(g -> byPair.computeIfAbsent(List.copyOf(g.keySet()), k -> new ArrayList<>()).add(g));
        List<DuelRow> rows = new ArrayList<>();
        byPair.forEach((pair, played) -> {
            int[] wins = new int[2];
            List<Integer> a = new ArrayList<>();
            List<Integer> b = new ArrayList<>();
            for (var g : played) {
                int sumA = g.get(pair.get(0)).stream().mapToInt(Integer::intValue).sum();
                int sumB = g.get(pair.get(1)).stream().mapToInt(Integer::intValue).sum();
                wins[0] += sumA < sumB ? 1 : 0;
                wins[1] += sumB < sumA ? 1 : 0;
                a.addAll(g.get(pair.get(0)));
                b.addAll(g.get(pair.get(1)));
            }
            LeaderboardRow ra = row(pair.get(0), a, 0, 0);
            LeaderboardRow rb = row(pair.get(1), b, 0, 0);
            rows.add(new DuelRow(pair.get(0), pair.get(1), played.size(), wins[0], wins[1],
                    played.size() - wins[0] - wins[1], ra.avgPlacement(), rb.avgPlacement(), ra.top4Rate(),
                    rb.top4Rate()));
        });
        rows.sort(Comparator.comparingInt(DuelRow::games).reversed().thenComparing(DuelRow::botA));
        return rows;
    }

    public static LeaderboardRow row(String bot, List<Integer> placements, int timeouts, int takenOverRounds) {
        int n = placements.size();
        int[] p = placements.stream().mapToInt(Integer::intValue).sorted().toArray();
        double sum = 0;
        int first = 0;
        int top4 = 0;
        for (int v : p) {
            sum += v;
            first += v == 1 ? 1 : 0;
            top4 += v <= 4 ? 1 : 0;
        }
        double median = n % 2 == 1 ? p[n / 2] : (p[n / 2 - 1] + p[n / 2]) / 2.0;
        return new LeaderboardRow(bot, n, sum / n, median, (double) first / n, (double) top4 / n, timeouts,
                takenOverRounds);
    }

    @Transactional(readOnly = true)
    public List<GameRow> recent(int limit) {
        return games.findAllByOrderByIdDesc(PageRequest.of(0, Math.max(1, Math.min(limit, 200)))).stream()
                .map(RecordService::toRow).toList();
    }

    @Transactional(readOnly = true)
    public Optional<GameRow> game(long id) {
        return games.findById(id).map(RecordService::toRow);
    }

    @Transactional(readOnly = true)
    public Optional<String> actionLog(long id) {
        return games.findById(id).map(RecordService::seedAndLog);
    }

    private static GameRow toRow(GameRecord g) {
        List<SeatRow> rows = g.getSeats().stream().map(s -> new SeatRow(s.getSeat(), s.getBotName(), s.getPlacement(),
                s.getHero(), s.getHeroZh(), s.getTimeouts(), s.getTakenOverRounds())).toList();
        return new GameRow(g.getId(), g.getTableId(), g.getMode(), g.getSeed(), g.getStartedAt(), g.getEndedAt(),
                Duration.between(g.getStartedAt(), g.getEndedAt()).toMillis() / 1000.0, g.getTurns(), g.getBotSeats(),
                rows);
    }
}
