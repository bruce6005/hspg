package com.bgarena.modules.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.bgarena.config.ArenaProperties;
import com.bgarena.modules.auth.model.Bot;
import com.bgarena.modules.auth.model.Session;
import com.bgarena.modules.auth.repository.BotRepository;
import com.bgarena.modules.auth.repository.SessionRepository;

/**
 * Website accounts. An account is a bot with a password: one person, one bot name. Logging in
 * gives the browser a session; a logged-in person can have a new bot key issued.
 */
@Service
public class AccountService {
    public static final Duration SESSION_LIFE = Duration.ofDays(30);
    public static final int MIN_PASSWORD = 8;
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]{2,20}");
    private static final int ITERATIONS = 210_000;
    /** Checked when the name is unknown, so a wrong name takes as long as a wrong password. */
    private static final String DUMMY_HASH = hashPassword("not-a-real-password", new byte[16]);

    public enum Refusal { CLOSED, BAD_INVITE, BAD_NAME, WEAK_PASSWORD, NAME_TAKEN, BAD_LOGIN }

    public static class Refused extends RuntimeException {
        private final Refusal why;

        public Refused(Refusal why) {
            super(why.name());
            this.why = why;
        }

        public Refusal why() { return why; }
    }

    private final BotRepository bots;
    private final SessionRepository sessions;
    private final ArenaProperties props;
    private final SecureRandom random = new SecureRandom();

    public AccountService(BotRepository bots, SessionRepository sessions, ArenaProperties props) {
        this.bots = bots;
        this.sessions = sessions;
        this.props = props;
    }

    public boolean registrationOpen() {
        return props.inviteCode() != null && !props.inviteCode().isBlank();
    }

    /** Makes the account and logs it in; returns the session token for the cookie. */
    @Transactional
    public String register(String name, String password, String invite) {
        if (!registrationOpen()) {
            throw new Refused(Refusal.CLOSED);
        }
        if (invite == null || !sameText(invite.trim(), props.inviteCode().trim())) {
            throw new Refused(Refusal.BAD_INVITE);
        }
        if (name == null || !NAME.matcher(name).matches()) {
            throw new Refused(Refusal.BAD_NAME);
        }
        if (password == null || password.length() < MIN_PASSWORD || password.length() > 200) {
            throw new Refused(Refusal.WEAK_PASSWORD);
        }
        if (bots.findByName(name).isPresent()) {
            throw new Refused(Refusal.NAME_TAKEN);
        }
        // The bot starts with a key nobody knows; the owner gets one by asking for it after login.
        Bot bot = new Bot(name, BotService.hash(randomToken()));
        bot.setPasswordHash(hashPassword(password, randomBytes(16)));
        try {
            bots.saveAndFlush(bot);
        } catch (DataIntegrityViolationException e) {
            throw new Refused(Refusal.NAME_TAKEN); // someone took the name a moment ago
        }
        return openSession(bot);
    }

    /**
     * Takes a free name for a bot without an account and returns its key. Whoever asked first keeps
     * the name: a name that exists in any form is refused, so nobody can take over another bot.
     */
    @Transactional
    public String join(String name) {
        if (!props.openJoin()) {
            throw new Refused(Refusal.CLOSED);
        }
        if (name == null || !NAME.matcher(name).matches()) {
            throw new Refused(Refusal.BAD_NAME);
        }
        if (bots.findByName(name).isPresent()) {
            throw new Refused(Refusal.NAME_TAKEN);
        }
        String key = randomToken();
        try {
            bots.saveAndFlush(new Bot(name, BotService.hash(key)));
        } catch (DataIntegrityViolationException e) {
            throw new Refused(Refusal.NAME_TAKEN); // someone took the name a moment ago
        }
        return key;
    }

    @Transactional
    public String login(String name, String password) {
        Bot bot = name == null ? null : bots.findByName(name).orElse(null);
        String stored = bot == null || bot.getPasswordHash() == null ? DUMMY_HASH : bot.getPasswordHash();
        boolean ok = checkPassword(password == null ? "" : password, stored);
        if (!ok || bot == null || bot.getPasswordHash() == null) {
            throw new Refused(Refusal.BAD_LOGIN);
        }
        sessions.deleteByExpiresAtBefore(Instant.now());
        return openSession(bot);
    }

    /** The bot name this session token belongs to. */
    @Transactional(readOnly = true)
    public Optional<String> who(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        return sessions.findByTokenHash(BotService.hash(token))
                .filter(s -> s.getExpiresAt().isAfter(Instant.now()))
                .map(s -> s.getBot().getName());
    }

    public void logout(String token) {
        if (token != null && !token.isBlank()) {
            sessions.deleteByTokenHash(BotService.hash(token));
        }
    }

    /** Issues a new bot key and returns it. The key before it stops working. */
    @Transactional
    public String newKey(String botName) {
        Bot bot = bots.findByName(botName).orElseThrow();
        String key = randomToken();
        bot.setKeyHash(BotService.hash(key));
        return key;
    }

    private String openSession(Bot bot) {
        String token = randomToken();
        sessions.save(new Session(BotService.hash(token), bot, Instant.now().plus(SESSION_LIFE)));
        return token;
    }

    private String randomToken() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(24));
    }

    private byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        random.nextBytes(b);
        return b;
    }

    static String hashPassword(String password, byte[] salt) {
        Base64.Encoder b64 = Base64.getEncoder().withoutPadding();
        return "pbkdf2$" + ITERATIONS + "$" + b64.encodeToString(salt) + "$"
                + b64.encodeToString(pbkdf2(password, salt, ITERATIONS));
    }

    static boolean checkPassword(String password, String stored) {
        String[] p = stored.split("\\$");
        if (p.length != 4 || !"pbkdf2".equals(p[0])) {
            return false;
        }
        byte[] salt = Base64.getDecoder().decode(p[2]);
        byte[] want = Base64.getDecoder().decode(p[3]);
        return MessageDigest.isEqual(want, pbkdf2(password, salt, Integer.parseInt(p[1])));
    }

    private static byte[] pbkdf2(String password, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean sameText(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
