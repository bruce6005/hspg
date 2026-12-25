package com.bgarena.modules.auth.controller;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.bgarena.modules.auth.service.AccountService;
import com.bgarena.modules.auth.service.AccountService.Refused;
import com.bgarena.modules.match.service.Conn;
import com.bgarena.modules.match.service.Lobby;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Register, log in, log out, and have a bot key issued. The session lives in an HttpOnly cookie.
 * Every change here must be a POST declared as JSON, which a form on another site cannot send;
 * the cookie is SameSite=Lax as well, so it is not attached to such a request in the first place.
 */
@RestController
@RequestMapping("/api")
public class AccountController {
    private static final String COOKIE = "arena_session";
    private static final int ATTEMPTS_PER_MINUTE = 30;

    public record Credentials(String name, String password, String invite) {
    }

    public record Join(String name) {
    }

    private final AccountService accounts;
    private final Lobby lobby;
    private long windowStart;
    private int attempts;

    public AccountController(AccountService accounts, Lobby lobby) {
        this.accounts = accounts;
        this.lobby = lobby;
    }

    @GetMapping("/account")
    public Map<String, Object> me(@CookieValue(name = COOKIE, required = false) String token) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("registrationOpen", accounts.registrationOpen());
        m.put("user", accounts.who(token).map(this::user).orElse(null));
        return m;
    }

    @PostMapping(value = "/account/register", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> register(@RequestBody Credentials c, HttpServletRequest req) {
        if (tooMany()) {
            return refuse(HttpStatus.TOO_MANY_REQUESTS, "too_many");
        }
        try {
            String token = accounts.register(c.name(), c.password(), c.invite());
            return loggedIn(token, c.name(), req);
        } catch (Refused e) {
            return refuse(e);
        }
    }

    /** Join without an account: a free name in, a key for it out. The example bot calls this itself. */
    @PostMapping(value = "/join", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> join(@RequestBody Join j) {
        if (tooMany()) {
            return refuse(HttpStatus.TOO_MANY_REQUESTS, "too_many");
        }
        try {
            String key = accounts.join(j.name());
            return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(Map.of("bot", j.name(), "key", key));
        } catch (Refused e) {
            return refuse(e);
        }
    }

    @PostMapping(value = "/account/login", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> login(@RequestBody Credentials c, HttpServletRequest req) {
        if (tooMany()) {
            return refuse(HttpStatus.TOO_MANY_REQUESTS, "too_many");
        }
        try {
            return loggedIn(accounts.login(c.name(), c.password()), c.name(), req);
        } catch (Refused e) {
            return refuse(HttpStatus.UNAUTHORIZED, "bad_login");
        }
    }

    @PostMapping(value = "/account/logout", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> logout(@CookieValue(name = COOKIE, required = false) String token,
            HttpServletRequest req) {
        accounts.logout(token);
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, cookie("", 0, req)).body(Map.of("ok", true));
    }

    /** Issues a new key for the logged-in person's bot. It is shown once; the old one stops working. */
    @PostMapping(value = "/account/key", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> newKey(@CookieValue(name = COOKIE, required = false) String token) {
        Optional<String> bot = accounts.who(token);
        if (bot.isEmpty()) {
            return refuse(HttpStatus.UNAUTHORIZED, "not_logged_in");
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(Map.of("bot", bot.get(), "key", accounts.newKey(bot.get())));
    }

    private ResponseEntity<?> loggedIn(String token, String name, HttpServletRequest req) {
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookie(token, AccountService.SESSION_LIFE.toSeconds(), req))
                .body(Map.of("user", user(name)));
    }

    private Map<String, Object> user(String name) {
        Conn conn = lobby.conn(name);
        return Map.of("name", name, "connected", conn != null && conn.isOpen());
    }

    private static String cookie(String value, long maxAge, HttpServletRequest req) {
        // Behind Caddy the request itself is plain HTTP; the proxy says what the browser used.
        boolean https = req.isSecure() || "https".equalsIgnoreCase(req.getHeader("X-Forwarded-Proto"));
        return ResponseCookie.from(COOKIE, value).httpOnly(true).secure(https).sameSite("Lax").path("/")
                .maxAge(maxAge).build().toString();
    }

    private static ResponseEntity<?> refuse(Refused e) {
        return refuse(switch (e.why()) {
            case CLOSED, BAD_INVITE -> HttpStatus.FORBIDDEN;
            case NAME_TAKEN -> HttpStatus.CONFLICT;
            default -> HttpStatus.BAD_REQUEST;
        }, e.why().name().toLowerCase());
    }

    private static ResponseEntity<?> refuse(HttpStatus status, String code) {
        return ResponseEntity.status(status).body(Map.of("error", code));
    }

    /** One shared limit on join, register and login attempts: slows password and invite-code guessing. */
    private synchronized boolean tooMany() {
        long now = System.currentTimeMillis();
        if (now - windowStart > 60_000) {
            windowStart = now;
            attempts = 0;
        }
        return ++attempts > ATTEMPTS_PER_MINUTE;
    }
}
