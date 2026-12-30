package com.bgarena.modules.match.service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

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
        // A state is about 110 KB, and a bot may get one for each of 4 seats in each of its games at once.
        this.out = new ConcurrentWebSocketSessionDecorator(session, 10_000, 16 * 1024 * 1024);
    }

    public String bot() { return bot; }
    public boolean isOpen() { return raw.isOpen(); }
    public long lastSeen() { return lastSeen; }
    public void touch() { lastSeen = System.currentTimeMillis(); }

    /** Returns false when the message could not be delivered. */
    public boolean send(JsonNode message) {
        return send(message.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * The same for a message that is JSON text (UTF-8) already. Given as bytes, because the session
     * asks for the length twice, and for a message made from a String it is encoded for that each time.
     */
    public boolean send(byte[] message) {
        if (!raw.isOpen()) {
            return false;
        }
        try {
            out.sendMessage(new TextMessage(message));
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
