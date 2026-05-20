package com.giggle.llm_orchestration.orchestrator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.giggle.llm_orchestration.model.GraphEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;

/**
 * Manages SSE connections per conversation and broadcasts graph events
 * to all connected clients for a given conversation.
 */
@Component
public class GraphEventBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(GraphEventBroadcaster.class);
    private static final long SSE_TIMEOUT = 5 * 60 * 1000L; // 5 minutes

    private final ConcurrentHashMap<String, List<SseEmitter>> emitters = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * Register a new SSE emitter for a conversation.
     */
    public SseEmitter subscribe(String conversationId) {
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT);
        List<SseEmitter> list = emitters.computeIfAbsent(conversationId, k -> new CopyOnWriteArrayList<>());
        list.add(emitter);

        emitter.onCompletion(() -> {
            list.remove(emitter);
            if (list.isEmpty()) emitters.remove(conversationId);
            log.debug("SSE emitter completed for conversation {}", conversationId);
        });
        emitter.onTimeout(() -> {
            list.remove(emitter);
            if (list.isEmpty()) emitters.remove(conversationId);
            log.debug("SSE emitter timed out for conversation {}", conversationId);
        });
        emitter.onError(ex -> {
            list.remove(emitter);
            if (list.isEmpty()) emitters.remove(conversationId);
            log.debug("SSE emitter error for conversation {}: {}", conversationId, ex.getMessage());
        });

        log.info("SSE subscriber registered for conversation {}", conversationId);
        return emitter;
    }

    /**
     * Broadcast a graph event to all SSE subscribers for a conversation.
     */
    public void broadcast(GraphEvent event) {
        List<SseEmitter> list = emitters.get(event.conversationId());
        if (list == null || list.isEmpty()) {
            log.debug("No SSE subscribers for conversation {}", event.conversationId());
            return;
        }

        log.info("Broadcasting {} event for conversation {} (node: {})",
                event.type(), event.conversationId(), event.node());

        List<SseEmitter> deadEmitters = new java.util.ArrayList<>();

        for (SseEmitter emitter : list) {
            try {
                String json = objectMapper.writeValueAsString(event);
                emitter.send(SseEmitter.event()
                        .name(event.type())
                        .data(json));
            } catch (IOException e) {
                deadEmitters.add(emitter);
            }
        }

        list.removeAll(deadEmitters);

        // If this is a terminal event, complete all emitters
        if ("COMPLETE".equals(event.type()) || "ERROR".equals(event.type())) {
            for (SseEmitter emitter : list) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {}
            }
            emitters.remove(event.conversationId());
        }
    }
}
