package com.bgarena.modules.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.bgarena.modules.auth.model.Bot;
import com.bgarena.modules.auth.repository.BotRepository;

@Service
public class BotService {
    private final BotRepository repo;

    public BotService(BotRepository repo) {
        this.repo = repo;
    }

    /** Creates the bot, or replaces its key when the name already exists. */
    @Transactional
    public Bot register(String name, String key) {
        String hash = hash(key);
        Bot bot = repo.findByName(name).orElse(null);
        if (bot == null) {
            return repo.save(new Bot(name, hash));
        }
        bot.setKeyHash(hash);
        return bot;
    }

    @Transactional(readOnly = true)
    public Optional<Bot> authenticate(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        return repo.findByKeyHash(hash(key));
    }

    static String hash(String key) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
