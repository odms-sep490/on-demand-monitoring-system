package com.ondemandmonitoring.config;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;

@Component
@Slf4j
public class AccountSockets {
    static final String AUTH = AccountSockets.class.getName();
    private final ConcurrentHashMap<String,WebSocketSession> sessions = new ConcurrentHashMap<>();

    public WebSocketHandler track(WebSocketHandler delegate) {
        return new WebSocketHandlerDecorator(delegate) {
            @Override public void afterConnectionEstablished(WebSocketSession session) throws Exception {
                super.afterConnectionEstablished(session);
                sessions.put(session.getId(), session);
            }

            @Override public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
                sessions.remove(session.getId());
                super.afterConnectionClosed(session, status);
            }
        };
    }

    // An established STOMP connection must not outlive its access token.
    @Scheduled(fixedDelayString = "${app.ws.expiry-check-ms:15000}")
    public void closeExpiredSessions() {
        for (var session : sessions.values()) {
            try {
                if (session.isOpen() && session.getAttributes().get(AUTH) instanceof java.time.Instant expiry
                        && !expiry.isAfter(java.time.Instant.now()))
                    session.close(new CloseStatus(4002, "Token expired"));
            } catch (IOException | RuntimeException failure) {
                log.warn("Session check failed: {}", failure.getClass().getSimpleName());
            }
        }
    }
}
