package com.bgarena.modules.match.service;

import java.io.IOException;

import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import com.fasterxml.jackson.databind.JsonNode;

/** One bot's live connection. Sending is safe from any thread. */
public class Conn {
    private final String bot;
    private final WebSocketSession raw;
    private final WebSocketSession out;
    private volatile long lastSeen = System.currentTimeMillis();

    public Conn(String bot, WebSocketSession session) {
        this.bot = bot;
        this.raw = session;
        this.out = new ConcurrentWebSocketSessionDecorator(session, 10_000, 4 * 1024 * 1024);
    }

    public String bot() { return bot; }
    public boolean isOpen() { return raw.isOpen(); }
    public long lastSeen() { return lastSeen; }
    public void touch() { lastSeen = System.currentTimeMillis(); }

    /** Returns false when the message could not be delivered. */
    public boolean send(JsonNode message) {
        if (!raw.isOpen()) {
            return false;
        }
        try {
            out.sendMessage(new TextMessage(message.toString()));
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    public void close(String reason) {
        try {
            out.close(CloseStatus.NORMAL.withReason(reason));
        } catch (IOException | RuntimeException ignored) {
            // already gone
        }
    }
}
