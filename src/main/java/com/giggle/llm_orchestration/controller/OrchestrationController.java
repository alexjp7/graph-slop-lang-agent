package com.giggle.llm_orchestration.controller;

import com.giggle.llm_orchestration.model.ChatRequest;
import com.giggle.llm_orchestration.model.OrchestrationResponse;
import com.giggle.llm_orchestration.orchestrator.GraphEventBroadcaster;
import com.giggle.llm_orchestration.orchestrator.OrchestrationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/**
 * REST endpoints for chat and SSE graph event streaming.
 */
@RestController
@RequestMapping("/api")
public class OrchestrationController {

    private static final Logger log = LoggerFactory.getLogger(OrchestrationController.class);

    private final OrchestrationService orchestrationService;
    private final GraphEventBroadcaster broadcaster;

    public OrchestrationController(OrchestrationService orchestrationService,
                                    GraphEventBroadcaster broadcaster) {
        this.orchestrationService = orchestrationService;
        this.broadcaster = broadcaster;
    }

    /**
     * Synchronous chat endpoint (backward-compatible).
     */
    @PostMapping("/chat")
    public ResponseEntity<OrchestrationResponse> chat(@RequestBody ChatRequest request) {
        log.info("Received chat request: conversationId={}, message={}",
                request.conversationId(), request.message());

        if (request.message() == null || request.message().isBlank()) {
            return ResponseEntity.badRequest().build();
        }

        OrchestrationResponse response = orchestrationService.processMessage(
                request.conversationId(),
                request.message()
        );

        return ResponseEntity.ok(response);
    }

    /**
     * Start an async chat and return the conversationId immediately.
     * The client should then connect to the SSE endpoint to receive graph events.
     */
    @PostMapping("/chat/async")
    public ResponseEntity<Map<String, String>> chatAsync(@RequestBody ChatRequest request) {
        if (request.message() == null || request.message().isBlank()) {
            return ResponseEntity.badRequest().build();
        }

        String conversationId = request.conversationId();
        if (conversationId == null || conversationId.isBlank()) {
            conversationId = orchestrationService.newConversationId();
        }

        log.info("Starting async chat: conversationId={}, message={}", conversationId, request.message());

        // Fire and forget — events will be streamed via SSE
        orchestrationService.processMessageAsync(conversationId, request.message());

        return ResponseEntity.ok(Map.of("conversationId", conversationId));
    }

    /**
     * SSE endpoint for streaming graph events for a conversation.
     * The client connects here after POSTing to /chat/async.
     */
    @GetMapping(value = "/graph/events/{conversationId}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter graphEvents(@PathVariable String conversationId) {
        log.info("SSE subscription requested for conversation {}", conversationId);
        return broadcaster.subscribe(conversationId);
    }
}
