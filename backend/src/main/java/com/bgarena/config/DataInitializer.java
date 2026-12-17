package com.bgarena.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import com.bgarena.modules.auth.service.BotService;

/** Registers the development keys from arena.dev-keys ("name:key,name:key"). */
@Component
public class DataInitializer implements CommandLineRunner {
    private static final Logger log = LoggerFactory.getLogger(DataInitializer.class);
    private final ArenaProperties props;
    private final BotService bots;

    public DataInitializer(ArenaProperties props, BotService bots) {
        this.props = props;
        this.bots = bots;
    }

    @Override
    public void run(String... args) {
        String keys = props.devKeys();
        if (keys == null || keys.isBlank()) {
            return;
        }
        for (String pair : keys.split(",")) {
            String[] nk = pair.trim().split(":", 2);
            if (nk.length == 2 && !nk[0].isBlank() && !nk[1].isBlank()) {
                bots.register(nk[0].trim(), nk[1].trim());
                log.info("development key registered for bot '{}'", nk[0].trim());
            }
        }
    }
}
