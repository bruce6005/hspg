package com.bgarena.modules.record.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.bgarena.modules.record.model.SeatRecord;

public interface SeatRecordRepository extends JpaRepository<SeatRecord, Long> {
    @Query("select s from SeatRecord s join s.game g where s.bot is not null and g.botSeats >= :minBots")
    List<SeatRecord> findBotSeats(@Param("minBots") int minBots);
}
