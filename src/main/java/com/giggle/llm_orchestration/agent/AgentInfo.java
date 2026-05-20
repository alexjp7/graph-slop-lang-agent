package com.giggle.llm_orchestration.agent;

/**
 * Metadata about an agent — its name, description, system prompt, and tools.
 * Used by the orchestrator to decide routing and by agent nodes to configure the ChatClient.
 */
public record AgentInfo(
        /** Unique name used in routing (e.g. "risk", "incident", "task") */
        String name,
        /** Human-readable description of this agent's capabilities (shown to orchestrator LLM) */
        String description,
        /** System prompt that defines this agent's persona and instructions */
        String systemPrompt,
        /** Tool instances containing @Tool-annotated methods for Spring AI */
        Object[] tools
) {}
