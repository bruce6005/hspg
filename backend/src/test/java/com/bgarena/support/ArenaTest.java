package com.bgarena.support;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Starts the whole backend on a free port with an in-memory database and the fake engine. Tests
 * talk to it from outside, over WebSocket and HTTP, the way bots and browsers do.
 *
 * Each test uses its own bot (t1 to t12, key "key-t1" ...), so a game one test leaves behind
 * never gets in the way of another.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class ArenaTest {
    protected static final FakeEngine ENGINE = FakeEngine.start();
    protected static final String INVITE = "test-invite";

    @Autowired
    private Environment env;

    @DynamicPropertySource
    static void arena(DynamicPropertyRegistry r) {
        StringBuilder keys = new StringBuilder();
        for (int i = 1; i <= 12; i++) {
            keys.append(i == 1 ? "" : ",").append("t").append(i).append(":key-t").append(i);
        }
        r.add("arena.engine-url", ENGINE::url);
        r.add("arena.bot-keys", keys::toString);
        r.add("arena.invite-code", () -> INVITE);
        r.add("arena.lobby-wait-ms", () -> 100);
        r.add("spring.datasource.url", () -> "jdbc:h2:mem:arena-test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1");
    }

    protected int port() {
        return Integer.parseInt(env.getProperty("local.server.port"));
    }

    protected static String key(String bot) {
        return "key-" + bot;
    }
}
