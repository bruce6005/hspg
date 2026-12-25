package com.bgarena.modules.record.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;

@Entity
@Table(name = "games")
public class GameRecord {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 16)
    private String tableId;

    @Column(nullable = false, length = 16)
    private String mode;

    @Column(nullable = false)
    private long seed;

    @Column(nullable = false)
    private Instant startedAt;

    @Column(nullable = false)
    private Instant endedAt;

    @Column(nullable = false)
    private int turns;

    /** Seats played by connected bots, as opposed to built-in ones. */
    @Column(nullable = false)
    private int botSeats;

    /** [[seat, action], ...] in the order applied; with the seed it replays the game. */
    @Column(nullable = false, columnDefinition = "text")
    private String actionLog;

    /**
     * What the engine's /replay/summary answered for this game, kept so it is computed once.
     * Null until first asked for.
     */
    @Column(columnDefinition = "text")
    private String summary;

    @OneToMany(mappedBy = "game", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("seat")
    private List<SeatRecord> seats = new ArrayList<>();

    protected GameRecord() {
    }

    public GameRecord(String tableId, String mode, long seed, Instant startedAt, Instant endedAt, int turns,
            int botSeats, String actionLog) {
        this.tableId = tableId;
        this.mode = mode;
        this.seed = seed;
        this.startedAt = startedAt;
        this.endedAt = endedAt;
        this.turns = turns;
        this.botSeats = botSeats;
        this.actionLog = actionLog;
    }

    public Long getId() { return id; }
    public String getTableId() { return tableId; }
    public String getMode() { return mode; }
    public long getSeed() { return seed; }
    public Instant getStartedAt() { return startedAt; }
    public Instant getEndedAt() { return endedAt; }
    public int getTurns() { return turns; }
    public int getBotSeats() { return botSeats; }
    public String getActionLog() { return actionLog; }
    public String getSummary() { return summary; }
    public List<SeatRecord> getSeats() { return seats; }
}
