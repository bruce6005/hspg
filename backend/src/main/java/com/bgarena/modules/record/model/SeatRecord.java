package com.bgarena.modules.record.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

@Entity
@Table(name = "seats")
public class SeatRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    private GameRecord game;

    @Column(nullable = false)
    private int seat;

    /** Null for a built-in bot. */
    @Column(length = 40)
    private String bot;

    @Column(nullable = false)
    private int placement;

    private String hero;
    private String heroZh;

    /** Turns the server had to end for this seat. */
    @Column(nullable = false)
    private int timeouts;

    /** Rounds the built-in bot played because the bot was disconnected. */
    @Column(nullable = false)
    private int takenOverRounds;

    protected SeatRecord() {
    }

    public SeatRecord(GameRecord game, int seat, String bot, int placement, String hero, String heroZh, int timeouts,
            int takenOverRounds) {
        this.game = game;
        this.seat = seat;
        this.bot = bot;
        this.placement = placement;
        this.hero = hero;
        this.heroZh = heroZh;
        this.timeouts = timeouts;
        this.takenOverRounds = takenOverRounds;
    }

    public GameRecord getGame() { return game; }
    public int getSeat() { return seat; }
    public String getBot() { return bot; }
    public int getPlacement() { return placement; }
    public String getHero() { return hero; }
    public String getHeroZh() { return heroZh; }
    public int getTimeouts() { return timeouts; }
    public int getTakenOverRounds() { return takenOverRounds; }
}
