package com.bgarena;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.bgarena.support.ArenaTest;
import com.bgarena.support.BotClient;
import com.bgarena.support.FakeEngine;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** What a bot can rely on when it talks to /play. One test per promise in the README's protocol table. */
class PlayProtocolTest extends ArenaTest {
    private static final int POLICY_VIOLATION = 1008;

    @Test
    void theFirstMessageMustBeHello() {
        try (BotClient bot = BotClient.connect(port())) {
            bot.send("ready", "mode", "practice");
            assertThat(bot.next("error").get("reason").asText()).contains("hello");
            assertThat(bot.closeCode()).isEqualTo(POLICY_VIOLATION);
        }
    }

    @Test
    void anUnknownKeyIsTurnedAway() {
        try (BotClient bot = BotClient.connect(port())) {
            bot.send("hello", "key", "not-a-key");
            assertThat(bot.next("error").get("reason").asText()).isEqualTo("unknown key");
            assertThat(bot.closeCode()).isEqualTo(POLICY_VIOLATION);
        }
    }

    @Test
    void aKnownKeyIsWelcomedByName() {
        try (BotClient bot = BotClient.connect(port())) {
            bot.send("hello", "key", key("t1"));
            JsonNode welcome = bot.next("welcome");
            assertThat(welcome.get("bot").asText()).isEqualTo("t1");
            assertThat(welcome.get("resumed").asBoolean()).isFalse();
            assertThat(welcome.get("turn_seconds").asInt()).isEqualTo(60);
        }
    }

    @Test
    void practiceSeatsTheBotWithSevenBuiltInBotsAndAsksItToMove() {
        try (BotClient bot = BotClient.hello(port(), key("t2"))) {
            bot.send("ready", "mode", "practice");
            JsonNode start = bot.next("game_start");
            int seat = start.get("seat").asInt();
            assertThat(start.get("seats")).hasSize(8);
            assertThat(start.get("seats").get(seat).asText()).isEqualTo("t2");
            assertThat(start.get("seats").findValuesAsText("")).isEmpty();
            long builtIn = 0;
            for (JsonNode s : start.get("seats")) {
                builtIn += s.asText().equals("(built-in)") ? 1 : 0;
            }
            assertThat(builtIn).isEqualTo(7);

            JsonNode state = bot.next("state");
            assertThat(state.get("seq").asLong()).isEqualTo(1);
            assertThat(state.get("seat").asInt()).isEqualTo(seat);
            assertThat(state.get("phase").asText()).isEqualTo("hero_select");
            assertThat(state.get("legal").findValuesAsText("name")).containsExactly("EndTurn", "Buy(0)");
            assertThat(state.get("seconds_left").asDouble()).isBetween(50.0, 60.0);
        }
    }

    /** Ends every turn it is asked about until its game is over; returns the game_over message. */
    private static JsonNode endEveryTurn(BotClient bot, java.util.Set<Integer> seatsAsked) {
        while (true) {
            JsonNode m = bot.next();
            if (m.get("type").asText().equals("game_over")) {
                return m;
            }
            assertThat(m.get("type").asText()).isEqualTo("state");
            seatsAsked.add(m.get("seat").asInt());
            bot.send("action", "seq", m.get("seq").asLong(), "action", 0);
        }
    }

    @Test
    void rankedGivesTwoBotsFourSeatsEachOverOneConnection() throws Exception {
        try (BotClient a = BotClient.hello(port(), key("t11")); BotClient b = BotClient.hello(port(), key("t12"))) {
            a.send("ready", "mode", "ranked");
            assertThat(a.next("queued").get("needed").asInt()).isEqualTo(2);
            assertThat(a.quietFor(300)).isTrue(); // never filled up with built-in bots
            b.send("ready", "mode", "duel"); // the name this mode had first
            b.next("queued");

            JsonNode start = a.next("game_start");
            b.next("game_start");
            assertThat(start.get("mode").asText()).isEqualTo("ranked");
            assertThat(start.get("your_seats")).hasSize(4);
            assertThat(start.get("turn_seconds").asInt()).isEqualTo(240);
            java.util.Set<Integer> mine = new java.util.TreeSet<>();
            start.get("your_seats").forEach(s -> mine.add(s.asInt()));
            for (int i = 0; i < 8; i++) {
                assertThat(start.get("seats").get(i).asText()).isEqualTo(mine.contains(i) ? "t11" : "t12");
            }

            java.util.Set<Integer> askedB = new java.util.TreeSet<>();
            var other = java.util.concurrent.CompletableFuture.supplyAsync(() -> endEveryTurn(b, askedB));
            java.util.Set<Integer> askedA = new java.util.TreeSet<>();
            JsonNode overA = endEveryTurn(a, askedA);
            JsonNode overB = other.get(10, java.util.concurrent.TimeUnit.SECONDS);
            assertThat(askedA).isEqualTo(mine);
            assertThat(askedB).hasSize(4).doesNotContainAnyElementsOf(mine);

            // the fake engine puts seat n in place n + 1
            double average = mine.stream().mapToInt(s -> s + 1).average().orElseThrow();
            assertThat(overA.get("average").asDouble()).isEqualTo(average);
            assertThat(overA.get("placements")).hasSize(4);
            assertThat(overA.get("average").asDouble() + overB.get("average").asDouble()).isEqualTo(9.0);
            assertThat(overA.get("result").asText())
                    .isEqualTo(average < 4.5 ? "win" : average > 4.5 ? "loss" : "draw");

            JsonNode duels = null;
            for (int i = 0; i < 50 && (duels == null || duels.isEmpty()); i++) {
                Thread.sleep(100); // the record is saved right after game_over
                duels = json("/api/duels");
            }
            assertThat(duels).hasSize(1);
            assertThat(duels.get(0).get("botA").asText()).isEqualTo("t11");
            assertThat(duels.get(0).get("games").asInt()).isEqualTo(1);
            assertThat(duels.get(0).get("avgA").asDouble()).isEqualTo(average);
            assertThat(json("/api/leaderboard?minBots=1").findValuesAsText("bot")).doesNotContain("t11", "t12");
        }
    }

    @Test
    void aMixedBotWaitsForAnotherOneAndIsNotGivenBuiltInBotsInstead() throws Exception {
        assertThat(json("/api/settings").get("rankedMaxWaitSeconds").asInt()).isZero();
        try (BotClient a = BotClient.hello(port(), key("t11"))) {
            a.send("ready", "mode", "mixed");
            a.next("queued");
            assertThat(a.quietFor(500)).isTrue();
        }
    }

    private JsonNode json(String path) throws Exception {
        return new ObjectMapper().readTree(HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port() + path)).build(),
                HttpResponse.BodyHandlers.ofString()).body());
    }

    @Test
    void anAnswerToAnOldStateIsRejectedAndNeverReachesTheEngine() {
        try (BotClient bot = BotClient.hello(port(), key("t3"))) {
            List<String> before = ENGINE.gameIds();
            bot.send("ready", "mode", "practice");
            bot.next("game_start");
            JsonNode state = bot.next("state");
            String game = newGame(before);
            int mine = state.get("seat").asInt();

            bot.send("action", "seq", state.get("seq").asLong() - 1, "action", 1);
            JsonNode rejected = bot.next("rejected");
            assertThat(rejected.get("reason").asText()).startsWith("stale");
            assertThat(ENGINE.logOf(game)).noneMatch(e -> e[0] == mine);

            // the state did not change, so the same seq still works
            bot.send("action", "seq", state.get("seq").asLong(), "action", 1);
            assertThat(bot.next("state").get("seq").asLong()).isEqualTo(2);
            assertThat(ENGINE.logOf(game)).anyMatch(e -> e[0] == mine && e[1] == 1);
        }
    }

    @Test
    void anActionTheEngineRefusesIsRejectedAndTheBotMayTryAgain() {
        try (BotClient bot = BotClient.hello(port(), key("t4"))) {
            bot.send("ready", "mode", "practice");
            bot.next("game_start");
            long seq = bot.next("state").get("seq").asLong();

            bot.send("action", "seq", seq, "action", 99999);
            assertThat(bot.next("rejected").get("reason").asText()).isEqualTo("unknown action id");

            bot.send("action", "seq", seq, "action", 1);
            assertThat(bot.next("state").get("seq").asLong()).isEqualTo(seq + 1);
        }
    }

    @Test
    void aMessageThatIsNotJsonGetsAnErrorAndTheConnectionStays() throws Exception {
        try (BotClient bot = BotClient.hello(port(), key("t5"))) {
            bot.raw("this is not JSON");
            assertThat(bot.next("error").get("reason").asText()).contains("JSON");
            bot.send("action", "seq", "one", "action", 1);
            assertThat(bot.next("error").get("reason").asText()).contains("integer");
            bot.send("dance");
            assertThat(bot.next("error").get("reason").asText()).contains("unknown message type");
            assertThat(bot.isOpen()).isTrue();
            bot.send("action", "seq", 1, "action", 0);
            assertThat(bot.next("rejected").get("reason").asText()).isEqualTo("you are not in a game");
        }
    }

    @Test
    void aBotThatReconnectsGetsItsGameBack() {
        long seq;
        try (BotClient first = BotClient.hello(port(), key("t6"))) {
            first.send("ready", "mode", "practice");
            first.next("game_start");
            seq = first.next("state").get("seq").asLong();
        }
        try (BotClient again = BotClient.connect(port())) {
            again.send("hello", "key", key("t6"));
            assertThat(again.next("welcome").get("resumed").asBoolean()).isTrue();
            JsonNode state = again.next("state");
            assertThat(state.get("seq").asLong()).isGreaterThan(seq);
            again.send("ready", "mode", "practice");
            assertThat(again.next("error").get("reason").asText()).isEqualTo("already in a game");
        }
    }

    @Test
    void aSecondConnectionWithTheSameKeyReplacesTheFirst() {
        try (BotClient first = BotClient.hello(port(), key("t7")); BotClient second = BotClient.hello(port(), key("t7"))) {
            assertThat(first.next("error").get("reason").asText()).isEqualTo("replaced by a newer connection");
            first.closeCode();
            second.send("ready", "mode", "practice");
            second.next("game_start");
        }
    }

    @Test
    void aGamePlayedToTheEndIsRecordedWithItsSeedAndEveryAction() throws Exception {
        try (BotClient bot = BotClient.hello(port(), key("t8"))) {
            List<String> before = ENGINE.gameIds();
            bot.send("ready", "mode", "practice");
            JsonNode start = bot.next("game_start");
            int seat = start.get("seat").asInt();
            String game = null;

            int states = 0;
            JsonNode m = bot.next("state");
            while (m.get("type").asText().equals("state")) {
                game = game == null ? newGame(before) : game;
                assertThat(m.get("turn").asInt()).isEqualTo(states);
                states++;
                bot.send("action", "seq", m.get("seq").asLong(), "action", 0);
                m = bot.next();
            }
            assertThat(states).isEqualTo(FakeEngine.LAST_TURN + 1);
            assertThat(m.get("type").asText()).isEqualTo("game_over");
            assertThat(m.get("placement").asInt()).isEqualTo(seat + 1);
            // every seat ended every round: 8 seats x 3 rounds
            assertThat(ENGINE.logOf(game)).hasSize(8 * (FakeEngine.LAST_TURN + 1));

            JsonNode record = recordOf(start.get("game").asText());
            assertThat(record.get("mode").asText()).isEqualTo("practice");
            assertThat(record.get("seed").asLong()).isEqualTo(start.get("seed").asLong());
            assertThat(record.get("turns").asInt()).isEqualTo(FakeEngine.LAST_TURN);
            JsonNode mine = record.get("seats").get(seat);
            assertThat(mine.get("bot").asText()).isEqualTo("t8");
            assertThat(mine.get("placement").asInt()).isEqualTo(seat + 1);
            assertThat(mine.get("hero").asText()).isEqualTo("Hero " + seat);
            assertThat(mine.get("timeouts").asInt()).isZero();

            // the bot is free again
            bot.send("ready", "mode", "practice");
            bot.next("game_start");
        }
    }

    @Test
    void mixedWaitsForTwoBotsAndSeatsThemAtTheSameTable() throws Exception {
        try (BotClient a = BotClient.hello(port(), key("t9")); BotClient b = BotClient.hello(port(), key("t10"))) {
            a.send("ready", "mode", "mixed");
            JsonNode queued = a.next("queued");
            assertThat(queued.get("waiting").asInt()).isEqualTo(1);
            assertThat(queued.get("needed").asInt()).isEqualTo(2);
            assertThat(a.quietFor(400)).as("one bot alone does not start a mixed game").isTrue();

            b.send("ready", "mode", "mixed");
            assertThat(b.next("queued").get("waiting").asInt()).isEqualTo(2);
            JsonNode startA = a.next("game_start");
            JsonNode startB = b.next("game_start");
            assertThat(startA.get("game").asText()).isEqualTo(startB.get("game").asText());
            assertThat(startA.get("mode").asText()).isEqualTo("mixed");
            assertThat(startA.get("seat").asInt()).isNotEqualTo(startB.get("seat").asInt());
            assertThat(startA.get("seats").findValuesAsText("")).isEmpty();
            assertThat(startA.get("seats").toString()).contains("\"t9\"").contains("\"t10\"");
        }
    }

    private static String newGame(List<String> before) {
        List<String> now = ENGINE.gameIds();
        assertThat(now).hasSize(before.size() + 1);
        return now.get(now.size() - 1);
    }

    /** The finished game's entry in GET /api/games; the table saves it just after game_over. */
    private JsonNode recordOf(String tableId) throws Exception {
        HttpClient http = HttpClient.newHttpClient();
        ObjectMapper json = new ObjectMapper();
        for (int i = 0; i < 50; i++) {
            HttpResponse<String> r = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port() + "/api/games")).build(),
                    HttpResponse.BodyHandlers.ofString());
            for (JsonNode g : json.readTree(r.body())) {
                if (tableId.equals(g.get("tableId").asText())) {
                    return g;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("game " + tableId + " was never recorded");
    }
}
