package com.bgarena.modules.record.repository;

import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import com.bgarena.modules.record.model.GameRecord;

public interface GameRecordRepository extends JpaRepository<GameRecord, Long> {
    List<GameRecord> findAllByOrderByIdDesc(Pageable page);
}
