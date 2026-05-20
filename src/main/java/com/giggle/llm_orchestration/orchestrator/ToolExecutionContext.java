package com.giggle.llm_orchestration.orchestrator;

/**
 * ThreadLocal context for tracking the current conversation and agent
 * during tool execution. Set before agent ChatClient calls, read by
 * the ToolCallAspect.
 */
public final class ToolExecutionContext {

    private static final ThreadLocal<String> CONVERSATION_ID = new ThreadLocal<>();
    private static final ThreadLocal<String> AGENT_NAME = new ThreadLocal<>();

    private ToolExecutionContext() {}

    public static void set(String conversationId, String agentName) {
        CONVERSATION_ID.set(conversationId);
        AGENT_NAME.set(agentName);
    }

    public static String getConversationId() {
        return CONVERSATION_ID.get();
    }

    public static String getAgentName() {
        return AGENT_NAME.get();
    }

    public static void clear() {
        CONVERSATION_ID.remove();
        AGENT_NAME.remove();
    }
}
