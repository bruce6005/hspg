package com.bgarena.modules.match.ws;

import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import com.bgarena.modules.auth.model.Bot;
import com.bgarena.modules.auth.service.BotService;
import com.bgarena.modules.match.service.Conn;
import com.bgarena.modules.match.service.Lobby;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The bot-facing endpoint, ws://host/play. Messages are JSON objects with a "type".
 * Bot to server: hello {key}, ready {mode}, action {seq, action}, pong.
 */
@Component
public class PlayHandler extends TextWebSocketHandler {
    private static final String CONN = "conn";
    private final ObjectMapper json = new ObjectMapper();
    private final BotService bots;
    private final Lobby lobby;

    public PlayHandler(BotService bots, Lobby lobby) {
        this.bots = bots;
        this.lobby = lobby;
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        JsonNode m;
        try {
            m = json.readTree(message.getPayload());
        } catch (JsonProcessingException e) {
            error(session, "messages must be JSON objects");
            return;
        }
        String type = m.path("type").asText("");
        Conn conn = (Conn) session.getAttributes().get(CONN);
        if (conn == null) {
            if (!"hello".equals(type)) {
                error(session, "say hello with your key first");
                session.close(CloseStatus.POLICY_VIOLATION);
                return;
            }
            Optional<Bot> bot = bots.authenticate(m.path("key").asText(""));
            if (bot.isEmpty()) {
                error(session, "unknown key");
                session.close(CloseStatus.POLICY_VIOLATION);
                return;
            }
            conn = new Conn(bot.get().getName(), session);
            session.getAttributes().put(CONN, conn);
            lobby.connected(conn);
            return;
        }
        conn.touch();
        switch (type) {
            case "ready" -> lobby.ready(conn, m.path("mode").asText("ranked"));
            case "action" -> {
                if (!m.path("action").isInt() || !m.path("seq").isIntegralNumber()) {
                    error(session, "an action needs integer fields 'seq' and 'action'");
                } else {
                    lobby.action(conn, m.get("seq").asLong(), m.get("action").asInt());
                }
            }
            case "pong", "ping" -> { /* any message counts as a sign of life */ }
            default -> error(session, "unknown message type '" + type + "'");
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        Conn conn = (Conn) session.getAttributes().get(CONN);
        if (conn != null) {
            lobby.disconnected(conn);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        // afterConnectionClosed follows and does the cleanup
    }

    private void error(WebSocketSession session, String reason) throws Exception {
        if (session.isOpen()) {
            session.sendMessage(
                    new TextMessage(json.createObjectNode().put("type", "error").put("reason", reason).toString()));
        }
    }
}
