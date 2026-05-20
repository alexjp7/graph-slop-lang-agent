package com.giggle.llm_orchestration.state;

import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Shared state for the orchestration graph.
 * Carries the user message, routing decisions, agent outputs, and final response
 * through all graph nodes.
 */
public class OrchestratorState extends AgentState {

    // --- State keys ---
    public static final String CONVERSATION_ID = "conversation_id";
    public static final String USER_MESSAGE = "user_message";
    public static final String SELECTED_AGENTS = "selected_agents";
    public static final String ROUTING_REASONING = "routing_reasoning";
    public static final String NEEDS_CLARIFICATION = "needs_clarification";
    public static final String CURRENT_AGENT_INDEX = "current_agent_index";
    public static final String AGENT_OUTPUTS = "agent_outputs";
    public static final String FINAL_RESPONSE = "final_response";

    /**
     * Schema defines how each state key is handled.
     * Most keys use a simple last-value-wins channel.
     * AGENT_OUTPUTS uses an appender to accumulate outputs from multiple agents.
     */
    public static final Map<String, Channel<?>> SCHEMA = Map.ofEntries(
            Map.entry(CONVERSATION_ID, Channels.base(() -> "")),
            Map.entry(USER_MESSAGE, Channels.base(() -> "")),
            Map.entry(SELECTED_AGENTS, Channels.base(() -> (Object) List.of())),
            Map.entry(ROUTING_REASONING, Channels.base(() -> "")),
            Map.entry(NEEDS_CLARIFICATION, Channels.base(() -> false)),
            Map.entry(CURRENT_AGENT_INDEX, Channels.base(() -> 0)),
            Map.entry(AGENT_OUTPUTS, Channels.appender(ArrayList::new)),
            Map.entry(FINAL_RESPONSE, Channels.base(() -> ""))
    );

    public OrchestratorState(Map<String, Object> initData) {
        super(initData);
    }

    // --- Typed accessors ---

    public String conversationId() {
        return this.<String>value(CONVERSATION_ID).orElse("");
    }

    public String userMessage() {
        return this.<String>value(USER_MESSAGE).orElse("");
    }

    @SuppressWarnings("unchecked")
    public List<String> selectedAgents() {
        return this.<List<String>>value(SELECTED_AGENTS).orElse(List.of());
    }

    public String routingReasoning() {
        return this.<String>value(ROUTING_REASONING).orElse("");
    }

    public boolean needsClarification() {
        return this.<Boolean>value(NEEDS_CLARIFICATION).orElse(false);
    }

    public int currentAgentIndex() {
        return this.<Integer>value(CURRENT_AGENT_INDEX).orElse(0);
    }

    @SuppressWarnings("unchecked")
    public List<String> agentOutputs() {
        return this.<List<String>>value(AGENT_OUTPUTS).orElse(List.of());
    }

    public String finalResponse() {
        return this.<String>value(FINAL_RESPONSE).orElse("");
    }
}
