package com.bgarena.modules.auth.model;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "bots")
public class Bot {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 40)
    private String name;

    /** SHA-256 of the key; the key itself is never stored. */
    @Column(nullable = false, unique = true, length = 64)
    private String keyHash;

    /**
     * Set for accounts made on the website ("pbkdf2$iterations$salt$hash"). Null for bots that
     * only exist through ARENA_BOT_KEYS: those cannot log in.
     */
    @Column(length = 200)
    private String passwordHash;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected Bot() {
    }

    public Bot(String name, String keyHash) {
        this.name = name;
        this.keyHash = keyHash;
    }

    public Long getId() { return id; }
    public String getName() { return name; }
    public String getKeyHash() { return keyHash; }
    public void setKeyHash(String keyHash) { this.keyHash = keyHash; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public Instant getCreatedAt() { return createdAt; }
}
