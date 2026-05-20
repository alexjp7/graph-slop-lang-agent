package com.giggle.llm_orchestration.orchestrator;

import com.giggle.llm_orchestration.model.GraphEvent;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

/**
 * AOP aspect that intercepts @Tool method calls to broadcast
 * TOOL_CALL events for real-time visualization.
 */
@Aspect
@Component
public class ToolCallAspect {

    private static final Logger log = LoggerFactory.getLogger(ToolCallAspect.class);

    private final GraphEventBroadcaster broadcaster;

    public ToolCallAspect(GraphEventBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    @Around("@annotation(tool)")
    public Object aroundToolCall(ProceedingJoinPoint pjp, Tool tool) throws Throwable {
        String conversationId = ToolExecutionContext.getConversationId();
        String agentName = ToolExecutionContext.getAgentName();

        // Extract tool info
        String methodName = pjp.getSignature().getName();
        String className = pjp.getTarget().getClass().getSimpleName();
        String toolDescription = tool.description();

        // Truncate description for display
        String shortDesc = toolDescription.length() > 80
                ? toolDescription.substring(0, 77) + "…"
                : toolDescription;

        log.info("[{}] Tool call: {}.{} (agent: {})", conversationId, className, methodName, agentName);

        if (conversationId != null) {
            broadcaster.broadcast(GraphEvent.toolCall(
                    conversationId,
                    agentName != null ? agentName : "unknown",
                    "🔧 " + className + "." + methodName + " — " + shortDesc
            ));
        }

        // Execute the actual tool
        Object result = pjp.proceed();

        log.info("[{}] Tool complete: {}.{}", conversationId, className, methodName);

        return result;
    }
}
