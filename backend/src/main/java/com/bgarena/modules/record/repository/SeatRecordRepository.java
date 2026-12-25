package com.bgarena.modules.record.repository;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.bgarena.modules.record.model.SeatRecord;

public interface SeatRecordRepository extends JpaRepository<SeatRecord, Long> {
    /** Duels are left out: four seats of one bot at one table say something else than one seat does. */
    @Query("select s from SeatRecord s join s.game g join fetch s.bot where g.botSeats >= :minBots and g.mode <> 'ranked'")
    List<SeatRecord> findBotSeats(@Param("minBots") int minBots);

    @Query("select s from SeatRecord s join fetch s.game g join fetch s.bot where g.mode = 'ranked' order by g.id")
    List<SeatRecord> findDuelSeats();

    /** One bot's seats with their games, newest game first. */
    @Query("select s from SeatRecord s join fetch s.game g where s.bot.name = :bot order by g.id desc")
    List<SeatRecord> findByBotNewestFirst(@Param("bot") String bot, Pageable page);
}
