package com.bgarena;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import com.bgarena.support.ArenaTest;
import com.bgarena.support.BotClient;
import com.fasterxml.jackson.databind.JsonNode;

/** The limits that keep one slow or broken bot from holding up a table, with small values so the tests are quick. */
@TestPropertySource(properties = { "arena.turn-seconds=1", "arena.max-rejected-per-turn=3",
        "arena.max-actions-per-turn=4" })
class TurnLimitsTest extends ArenaTest {

    @Test
    void aBotThatDoesNotAnswerInTimeHasItsTurnEndedForIt() {
        try (BotClient bot = BotClient.hello(port(), key("t1"))) {
            bot.send("ready", "mode", "practice");
            bot.next("game_start");
            JsonNode first = bot.next("state");
            assertThat(first.get("turn").asInt()).isZero();

            JsonNode forced = bot.next("turn_forced");
            assertThat(forced.get("reason").asText()).isEqualTo("time limit reached");
            assertThat(forced.get("turn").asInt()).isZero();
            // the game went on without waiting for it
            assertThat(bot.next("state").get("turn").asInt()).isEqualTo(1);
        }
    }

    @Test
    void tooManyRejectedActionsEndTheTurn() {
        try (BotClient bot = BotClient.hello(port(), key("t2"))) {
            bot.send("ready", "mode", "practice");
            bot.next("game_start");
            long seq = bot.next("state").get("seq").asLong();
            for (int i = 0; i < 3; i++) {
                bot.send("action", "seq", seq, "action", 99999);
                bot.next("rejected");
            }
            assertThat(bot.next("turn_forced").get("reason").asText()).isEqualTo("too many rejected actions");
        }
    }

    @Test
    void aTurnHasAnActionLimit() {
        try (BotClient bot = BotClient.hello(port(), key("t3"))) {
            bot.send("ready", "mode", "practice");
            bot.next("game_start");
            JsonNode m = bot.next("state");
            for (int i = 0; i < 3; i++) {
                bot.send("action", "seq", m.get("seq").asLong(), "action", 1);
                m = bot.next("state");
            }
            bot.send("action", "seq", m.get("seq").asLong(), "action", 1);
            assertThat(bot.next("turn_forced").get("reason").asText()).isEqualTo("action limit reached");
        }
    }
}
