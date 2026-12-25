package com.bgarena.modules.record.repository;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.bgarena.modules.record.model.GameRecord;

public interface GameRecordRepository extends JpaRepository<GameRecord, Long> {
    List<GameRecord> findAllByOrderByIdDesc(Pageable page);

    @Modifying
    @Transactional
    @Query("update GameRecord g set g.summary = :summary where g.id = :id")
    void setSummary(@Param("id") long id, @Param("summary") String summary);
}
