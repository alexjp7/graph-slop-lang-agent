package com.giggle.llm_orchestration.orchestrator;

import com.giggle.llm_orchestration.model.GraphEvent;
import com.giggle.llm_orchestration.model.OrchestrationResponse;
import com.giggle.llm_orchestration.state.OrchestratorState;
import org.bsc.langgraph4j.CompiledGraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Service that invokes the compiled LangGraph4j orchestration graph.
 * Supports both synchronous and async (SSE-backed) processing modes.
 */
@Service
public class OrchestrationService {

    private static final Logger log = LoggerFactory.getLogger(OrchestrationService.class);

    private final CompiledGraph<OrchestratorState> orchestrationGraph;
    private final GraphEventBroadcaster broadcaster;

    /** Stores completed responses for retrieval after SSE stream ends */
    private final ConcurrentHashMap<String, OrchestrationResponse> completedResponses = new ConcurrentHashMap<>();

    public OrchestrationService(CompiledGraph<OrchestratorState> orchestrationGraph,
                                 GraphEventBroadcaster broadcaster) {
        this.orchestrationGraph = orchestrationGraph;
        this.broadcaster = broadcaster;
    }

    /**
     * Generate a new conversation ID.
     */
    public String newConversationId() {
        return UUID.randomUUID().toString();
    }

    /**
     * Process a user message asynchronously through the LangGraph4j pipeline.
     * Events are streamed via the GraphEventBroadcaster; the final response
     * is stored for retrieval.
     */
    @Async
    public CompletableFuture<OrchestrationResponse> processMessageAsync(String conversationId, String userMessage) {
        log.info("[{}] Processing message async: {}", conversationId, userMessage);

        try {
            Map<String, Object> initialState = Map.of(
                    OrchestratorState.CONVERSATION_ID, conversationId,
                    OrchestratorState.USER_MESSAGE, userMessage
            );

            OrchestratorState finalState = null;
            for (var nodeOutput : orchestrationGraph.stream(initialState)) {
                log.info("[{}] Graph node completed: {}", conversationId, nodeOutput.node());
                finalState = nodeOutput.state();
            }

            if (finalState == null) {
                throw new IllegalStateException("Graph execution produced no output");
            }

            String response = finalState.finalResponse();
            List<String> agentsUsed = finalState.selectedAgents();

            log.info("[{}] Completed. Agents used: {}", conversationId, agentsUsed);

            OrchestrationResponse result = new OrchestrationResponse(conversationId, agentsUsed, response);
            completedResponses.put(conversationId, result);

            // Broadcast completion
            broadcaster.broadcast(GraphEvent.complete(conversationId, agentsUsed, response));

            return CompletableFuture.completedFuture(result);

        } catch (Exception e) {
            log.error("[{}] Error during orchestration: {}", conversationId, e.getMessage(), e);

            broadcaster.broadcast(GraphEvent.error(conversationId, e.getMessage()));

            OrchestrationResponse errorResult = new OrchestrationResponse(
                    conversationId, List.of(),
                    "An error occurred during processing: " + e.getMessage()
            );
            completedResponses.put(conversationId, errorResult);
            return CompletableFuture.completedFuture(errorResult);
        }
    }

    /**
     * Process a user message synchronously (for backward compatibility).
     */
    public OrchestrationResponse processMessage(String conversationId, String userMessage) {
        if (conversationId == null || conversationId.isBlank()) {
            conversationId = newConversationId();
        }

        log.info("[{}] Processing message: {}", conversationId, userMessage);

        try {
            Map<String, Object> initialState = Map.of(
                    OrchestratorState.CONVERSATION_ID, conversationId,
                    OrchestratorState.USER_MESSAGE, userMessage
            );

            OrchestratorState finalState = null;
            for (var nodeOutput : orchestrationGraph.stream(initialState)) {
                log.info("[{}] Graph node completed: {}", conversationId, nodeOutput.node());
                finalState = nodeOutput.state();
            }

            if (finalState == null) {
                throw new IllegalStateException("Graph execution produced no output");
            }

            String response = finalState.finalResponse();
            List<String> agentsUsed = finalState.selectedAgents();

            log.info("[{}] Completed. Agents used: {}", conversationId, agentsUsed);
            return new OrchestrationResponse(conversationId, agentsUsed, response);

        } catch (Exception e) {
            log.error("[{}] Error during orchestration: {}", conversationId, e.getMessage(), e);
            return new OrchestrationResponse(
                    conversationId, List.of(),
                    "An error occurred during processing: " + e.getMessage()
            );
        }
    }

    /**
     * Retrieve a completed response (used after SSE stream ends).
     */
    public OrchestrationResponse getCompletedResponse(String conversationId) {
        return completedResponses.remove(conversationId);
    }
}
