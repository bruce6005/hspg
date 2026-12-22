package com.bgarena.modules.auth.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** A logged-in browser. The cookie holds a random token; only its SHA-256 is stored. */
@Entity
@Table(name = "sessions")
public class Session {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(nullable = false, length = 40)
    private String bot;

    @Column(nullable = false)
    private Instant expiresAt;

    protected Session() {
    }

    public Session(String tokenHash, String bot, Instant expiresAt) {
        this.tokenHash = tokenHash;
        this.bot = bot;
        this.expiresAt = expiresAt;
    }

    public String getBot() { return bot; }
    public Instant getExpiresAt() { return expiresAt; }
}
