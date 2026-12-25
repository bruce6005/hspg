package com.bgarena.modules.auth.repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.bgarena.modules.auth.model.Bot;

public interface BotRepository extends JpaRepository<Bot, Long> {
    Optional<Bot> findByKeyHash(String keyHash);

    Optional<Bot> findByName(String name);

    List<Bot> findByNameIn(Collection<String> names);
}
