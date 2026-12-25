package com.bgarena.modules.record.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;

import com.bgarena.modules.auth.model.Bot;
import jakarta.persistence.Table;

@Entity
@Table(name = "seats")
public class SeatRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "game_id")
    private GameRecord game;

    @Column(nullable = false)
    private int seat;

    /** Null for a built-in bot. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bot_id")
    private Bot bot;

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

    public SeatRecord(GameRecord game, int seat, Bot bot, int placement, String hero, String heroZh, int timeouts,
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
    public Bot getBot() { return bot; }
    /** The bot's name, or null for a built-in bot. */
    public String getBotName() { return bot == null ? null : bot.getName(); }
    public int getPlacement() { return placement; }
    public String getHero() { return hero; }
    public String getHeroZh() { return heroZh; }
    public int getTimeouts() { return timeouts; }
    public int getTakenOverRounds() { return takenOverRounds; }
}
