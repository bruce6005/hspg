package com.bgarena;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import org.junit.jupiter.api.Test;

import com.bgarena.support.ArenaTest;
import com.bgarena.support.BotClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Website accounts over HTTP: who may register, what a session cookie allows, and how keys are issued. */
class AccountApiTest extends ArenaTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PASSWORD = "correct horse battery";
    private final HttpClient http = HttpClient.newHttpClient();

    private HttpResponse<String> post(String path, String body, String cookie, String contentType) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port() + path))
                .header("Content-Type", contentType).POST(HttpRequest.BodyPublishers.ofString(body));
        if (cookie != null) {
            b.header("Cookie", cookie);
        }
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String body, String cookie) throws Exception {
        return post(path, body, cookie, "application/json");
    }

    private JsonNode get(String path, String cookie) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port() + path));
        if (cookie != null) {
            b.header("Cookie", cookie);
        }
        return JSON.readTree(http.send(b.build(), HttpResponse.BodyHandlers.ofString()).body());
    }

    private static String credentials(String name, String password, String invite) {
        return JSON.createObjectNode().put("name", name).put("password", password).put("invite", invite).toString();
    }

    /** "arena_session=..." from a response's Set-Cookie header. */
    private static String sessionCookie(HttpResponse<String> r) {
        String set = r.headers().firstValue("Set-Cookie").orElseThrow();
        return set.substring(0, set.indexOf(';'));
    }

    private String register(String name) throws Exception {
        HttpResponse<String> r = post("/api/account/register", credentials(name, PASSWORD, INVITE), null);
        assertThat(r.statusCode()).isEqualTo(200);
        return sessionCookie(r);
    }

    @Test
    void registrationNeedsTheInviteCodeAValidNameAndALongEnoughPassword() throws Exception {
        assertThat(get("/api/account", null).get("registrationOpen").asBoolean()).isTrue();
        assertThat(post("/api/account/register", credentials("newbot", PASSWORD, "wrong"), null).statusCode())
                .isEqualTo(403);
        assertThat(post("/api/account/register", credentials("no spaces!", PASSWORD, INVITE), null).statusCode())
                .isEqualTo(400);
        assertThat(post("/api/account/register", credentials("newbot", "short", INVITE), null).statusCode())
                .isEqualTo(400);
        assertThat(get("/api/bots/newbot/games", null)).isEmpty();
    }

    @Test
    void registeringLogsInWithACookieThatPageScriptsCannotRead() throws Exception {
        HttpResponse<String> r = post("/api/account/register", credentials("cookiebot", PASSWORD, INVITE), null);
        assertThat(r.statusCode()).isEqualTo(200);
        String set = r.headers().firstValue("Set-Cookie").orElseThrow();
        assertThat(set).startsWith("arena_session=").contains("HttpOnly").contains("SameSite=Lax");
        assertThat(r.body()).doesNotContain(PASSWORD);

        JsonNode me = get("/api/account", sessionCookie(r));
        assertThat(me.get("user").get("name").asText()).isEqualTo("cookiebot");
        assertThat(me.get("user").get("connected").asBoolean()).isFalse();
        assertThat(get("/api/account", null).get("user").isNull()).isTrue();
    }

    @Test
    void aNameCanBeTakenOnlyOnce() throws Exception {
        register("onlyone");
        assertThat(post("/api/account/register", credentials("onlyone", PASSWORD, INVITE), null).statusCode())
                .isEqualTo(409);
    }

    @Test
    void loginNeedsTheRightPasswordAndLogoutEndsTheSession() throws Exception {
        String cookie = register("loginbot");
        assertThat(post("/api/account/logout", "{}", cookie).statusCode()).isEqualTo(200);
        assertThat(get("/api/account", cookie).get("user").isNull()).isTrue();

        assertThat(post("/api/account/login", credentials("loginbot", "wrong password", null), null).statusCode())
                .isEqualTo(401);
        HttpResponse<String> ok = post("/api/account/login", credentials("loginbot", PASSWORD, null), null);
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(get("/api/account", sessionCookie(ok)).get("user").get("name").asText()).isEqualTo("loginbot");
    }

    @Test
    void aBotThatOnlyHasAKeyFromTheEnvironmentCannotLogIn() throws Exception {
        // t1 exists (ARENA_BOT_KEYS) but has no password; its key must not work as one
        assertThat(post("/api/account/login", credentials("t1", key("t1"), null), null).statusCode()).isEqualTo(401);
    }

    @Test
    void aKeyIsIssuedOnlyToALoggedInUserAndANewKeyRetiresTheOldOne() throws Exception {
        assertThat(post("/api/account/key", "{}", null).statusCode()).isEqualTo(401);

        String cookie = register("keybot");
        HttpResponse<String> first = post("/api/account/key", "{}", cookie);
        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        String oldKey = JSON.readTree(first.body()).get("key").asText();
        assertThat(oldKey).hasSizeGreaterThanOrEqualTo(32);

        try (BotClient bot = BotClient.connect(port())) {
            bot.send("hello", "key", oldKey);
            assertThat(bot.next("welcome").get("bot").asText()).isEqualTo("keybot");
            assertThat(get("/api/account", cookie).get("user").get("connected").asBoolean()).isTrue();
        }

        String newKey = JSON.readTree(post("/api/account/key", "{}", cookie).body()).get("key").asText();
        assertThat(newKey).isNotEqualTo(oldKey);
        try (BotClient bot = BotClient.connect(port())) {
            bot.send("hello", "key", oldKey);
            assertThat(bot.next("error").get("reason").asText()).isEqualTo("unknown key");
        }
        try (BotClient bot = BotClient.connect(port())) {
            bot.send("hello", "key", newKey);
            bot.next("welcome");
        }
    }

    @Test
    void anyoneMayTakeAFreeNameAndPlayWithoutAnAccount() throws Exception {
        HttpResponse<String> r = post("/api/join", "{\"name\":\"guestbot\"}", null);
        assertThat(r.statusCode()).isEqualTo(200);
        try (BotClient bot = BotClient.connect(port())) {
            bot.send("hello", "key", JSON.readTree(r.body()).get("key").asText());
            assertThat(bot.next("welcome").get("bot").asText()).isEqualTo("guestbot");
        }
    }

    @Test
    void joiningCannotTakeOverANameThatExists() throws Exception {
        register("ownedbot");
        assertThat(post("/api/join", "{\"name\":\"ownedbot\"}", null).statusCode()).isEqualTo(409);
        assertThat(post("/api/join", "{\"name\":\"t1\"}", null).statusCode()).isEqualTo(409);
        assertThat(post("/api/join", "{\"name\":\"no spaces!\"}", null).statusCode()).isEqualTo(400);
        assertThat(post("/api/join", "{}", null).statusCode()).isEqualTo(400);
        try (BotClient bot = BotClient.connect(port())) {
            bot.send("hello", "key", key("t1"));
            bot.next("welcome");
        }
    }

    /** What the server receives when Caddy ends HTTPS in front of it: plain HTTP plus a header. */
    private int registerThroughHttpsProxy(String name, String origin) throws Exception {
        HttpRequest r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port() + "/api/account/register"))
                .header("Content-Type", "application/json").header("Origin", origin)
                .header("X-Forwarded-Proto", "https")
                .POST(HttpRequest.BodyPublishers.ofString(credentials(name, PASSWORD, INVITE))).build();
        return http.send(r, HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    @Test
    void aBrowserCanRegisterBehindTheHttpsProxyButNotFromAnotherSite() throws Exception {
        assertThat(registerThroughHttpsProxy("proxybot", "https://127.0.0.1")).isEqualTo(200);
        assertThat(registerThroughHttpsProxy("evilbot", "https://evil.example")).isEqualTo(403);
    }

    @Test
    void aFormPostFromAnotherSiteIsNotAccepted() throws Exception {
        String cookie = register("formbot");
        HttpResponse<String> r = post("/api/account/key", "", cookie, "application/x-www-form-urlencoded");
        assertThat(r.statusCode()).isEqualTo(415);
    }

    @Test
    void theSettingsPageShowsLimitsButNeverKeysOrTheInviteCode() throws Exception {
        HttpResponse<String> r = http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port() + "/api/settings")).build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode s = JSON.readTree(r.body());
        assertThat(s.get("turnSeconds").asInt()).isEqualTo(60);
        assertThat(s.get("rankedMinBots").asInt()).isEqualTo(2);
        assertThat(s.get("registrationOpen").asBoolean()).isTrue();
        assertThat(r.body()).doesNotContain(INVITE).doesNotContain("key-t1");
    }
}
