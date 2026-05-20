package com.giggle.llm_orchestration.graph;

import com.giggle.llm_orchestration.agent.AgentInfo;
import com.giggle.llm_orchestration.agent.AgentRegistry;
import com.giggle.llm_orchestration.model.GraphEvent;
import com.giggle.llm_orchestration.orchestrator.GraphEventBroadcaster;
import com.giggle.llm_orchestration.state.OrchestratorState;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.StateGraph;
import org.bsc.langgraph4j.action.EdgeAction;
import org.bsc.langgraph4j.action.NodeAction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.*;

import static org.bsc.langgraph4j.StateGraph.END;
import static org.bsc.langgraph4j.StateGraph.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;
import com.giggle.llm_orchestration.orchestrator.ToolExecutionContext;

/**
 * Configures and compiles the LangGraph4j StateGraph for the orchestration workflow.
 * Each node emits GraphEvents via the broadcaster for real-time UI visualization.
 *
 * Graph structure:
 *   START → orchestrator → (conditional) → agent_executor / direct_response
 *                                            ↓
 *                           (conditional) → agent_executor (loop) / synthesizer
 *                                                                       ↓
 *                                                                      END
 */
@Configuration
public class OrchestrationGraphConfig {

    private static final Logger log = LoggerFactory.getLogger(OrchestrationGraphConfig.class);

    private final ChatModel chatModel;
    private final AgentRegistry agentRegistry;
    private final GraphEventBroadcaster broadcaster;
    private final ChatMemory chatMemory;

    public OrchestrationGraphConfig(ChatModel chatModel,
                                     AgentRegistry agentRegistry,
                                     GraphEventBroadcaster broadcaster,
                                     ChatMemory chatMemory) {
        this.chatModel = chatModel;
        this.agentRegistry = agentRegistry;
        this.broadcaster = broadcaster;
        this.chatMemory = chatMemory;
    }

    /**
     * Build and compile the orchestration graph.
     */
    @Bean
    public CompiledGraph<OrchestratorState> orchestrationGraph() throws Exception {

        var graph = new StateGraph<>(OrchestratorState.SCHEMA, OrchestratorState::new)

                // --- Nodes ---
                .addNode("orchestrator", node_async(orchestratorNode()))
                .addNode("agent_executor", node_async(agentExecutorNode()))
                .addNode("direct_response", node_async(directResponseNode()))
                .addNode("clarification", node_async(clarificationNode()))
                .addNode("synthesizer", node_async(synthesizerNode()))

                // --- Edges ---

                // START → orchestrator
                .addEdge(START, "orchestrator")

                // orchestrator → conditional routing
                .addConditionalEdges("orchestrator",
                        edge_async((EdgeAction<OrchestratorState>) state -> {
                            if (state.needsClarification()) {
                                log.info("Routing: needs clarification → clarification");
                                return "clarification";
                            }
                            List<String> agents = state.selectedAgents();
                            if (agents.isEmpty()) {
                                log.info("Routing: no agents needed → direct_response");
                                return "direct_response";
                            }
                            log.info("Routing: agents {} → agent_executor", agents);
                            return "agent_executor";
                        }),
                        Map.of(
                                "agent_executor", "agent_executor",
                                "direct_response", "direct_response",
                                "clarification", "clarification"
                        ))

                // direct_response → END
                .addEdge("direct_response", END)

                // clarification → END
                .addEdge("clarification", END)

                // agent_executor → conditional: more agents or synthesize
                .addConditionalEdges("agent_executor",
                        edge_async((EdgeAction<OrchestratorState>) state -> {
                            int idx = state.currentAgentIndex();
                            int total = state.selectedAgents().size();
                            if (idx < total) {
                                log.info("Agent loop: {} of {} remaining → agent_executor", total - idx, total);
                                return "agent_executor";
                            }
                            log.info("All agents done → synthesizer");
                            return "synthesizer";
                        }),
                        Map.of(
                                "agent_executor", "agent_executor",
                                "synthesizer", "synthesizer"
                        ))

                // synthesizer → END
                .addEdge("synthesizer", END);

        return graph.compile();
    }

    // ============================
    // Node Implementations
    // ============================

    /**
     * Orchestrator node: analyzes user message and decides which agents to invoke.
     */
    private NodeAction<OrchestratorState> orchestratorNode() {
        return state -> {
            String convId = state.conversationId();
            String userMessage = state.userMessage();
            String agentCatalog = agentRegistry.getAgentCatalog();

            broadcaster.broadcast(GraphEvent.nodeStart(convId, "orchestrator", "Analyzing request and planning agent routing"));

            log.info("Orchestrator: analyzing message: {}", userMessage);

            ChatClient orchestratorClient = ChatClient.builder(chatModel)
                    .defaultSystem(buildOrchestratorPrompt())
                    .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                    .build();

            String response = orchestratorClient.prompt()
                    .system(s -> s.text(buildOrchestratorPrompt() + "\n\n" + agentCatalog))
                    .user(userMessage)
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, convId))
                    .call()
                    .content();

            log.info("Orchestrator LLM response: {}", response);

            // Parse the plan from LLM response
            String agentLine = "";
            String reasoningLine = "";

            for (String line : response.lines().toList()) {
                String trimmed = line.trim();
                if (trimmed.toUpperCase().startsWith("AGENTS:")) {
                    agentLine = trimmed.substring("AGENTS:".length()).trim();
                } else if (trimmed.toUpperCase().startsWith("REASONING:")) {
                    reasoningLine = trimmed.substring("REASONING:".length()).trim();
                }
            }

            List<String> agentNames;
            boolean needsClarify = false;

            if (agentLine.isEmpty() || agentLine.equalsIgnoreCase("none")) {
                agentNames = List.of();
            } else if (agentLine.equalsIgnoreCase("clarify")) {
                agentNames = List.of();
                needsClarify = true;
            } else {
                agentNames = Arrays.stream(agentLine.split(","))
                        .map(String::trim)
                        .filter(s -> !s.isEmpty())
                        .map(String::toLowerCase)
                        .toList();
            }

            log.info("Orchestrator plan: agents={}, clarify={}, reasoning={}", agentNames, needsClarify, reasoningLine);

            if (needsClarify) {
                broadcaster.broadcast(GraphEvent.clarification(convId, reasoningLine));
            } else {
                broadcaster.broadcast(GraphEvent.routing(convId, agentNames, reasoningLine));
            }
            broadcaster.broadcast(GraphEvent.nodeComplete(convId, "orchestrator", "Routing decided"));

            return Map.of(
                    OrchestratorState.SELECTED_AGENTS, agentNames,
                    OrchestratorState.ROUTING_REASONING, reasoningLine,
                    OrchestratorState.NEEDS_CLARIFICATION, needsClarify,
                    OrchestratorState.CURRENT_AGENT_INDEX, 0
            );
        };
    }

    /**
     * Agent executor node: runs the next agent in the plan using its tools.
     * Increments the agent index after execution so the conditional edge can loop.
     */
    private NodeAction<OrchestratorState> agentExecutorNode() {
        return state -> {
            String convId = state.conversationId();
            int idx = state.currentAgentIndex();
            List<String> agents = state.selectedAgents();
            String agentName = agents.get(idx);
            String userMessage = state.userMessage();

            AgentInfo agent = agentRegistry.getAgent(agentName)
                    .orElseThrow(() -> new IllegalStateException("Unknown agent: " + agentName));

            broadcaster.broadcast(GraphEvent.agentStart(convId, agentName, idx + 1, agents.size()));

            log.info("Executing agent '{}' ({}/{})", agentName, idx + 1, agents.size());

            ChatClient agentClient = ChatClient.builder(chatModel)
                    .defaultSystem(agent.systemPrompt())
                   // .defaultTools(/**  navigation/knowledgeb/my tasks**/)
                    .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                    .build();

            // Set context so ToolCallAspect can identify agent + conversation
            ToolExecutionContext.set(convId, agentName);
            String agentResponse;
            try {
                agentResponse = agentClient.prompt()
                        .user(userMessage)
                        .tools(agent.tools())
                        .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, convId))
                        .call()
                        .content();
            } finally {
                ToolExecutionContext.clear();
            }

            log.info("Agent '{}' completed", agentName);

            broadcaster.broadcast(GraphEvent.agentComplete(convId, agentName, idx + 1, agents.size()));

            // Format the output with agent name for the synthesizer
            String labeledOutput = "--- " + agentName.toUpperCase() + " AGENT OUTPUT ---\n" + agentResponse;

            return Map.of(
                    OrchestratorState.AGENT_OUTPUTS, labeledOutput,
                    OrchestratorState.CURRENT_AGENT_INDEX, idx + 1
            );
        };
    }

    /**
     * Direct response node: responds to the user without involving any specialist agents.
     */
    private NodeAction<OrchestratorState> directResponseNode() {
        return state -> {
            String convId = state.conversationId();
            String userMessage = state.userMessage();

            broadcaster.broadcast(GraphEvent.nodeStart(convId, "direct_response", "Generating direct response"));

            log.info("Direct response: no agents needed");

            ChatClient directClient = ChatClient.builder(chatModel)
                    .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                    .build();

            String response = directClient.prompt()
                    .system("""
                            You are a helpful risk management assistant. You can answer general questions
                            about risk management, incident handling, and task management concepts.

                            You have access to specialist agents for hands-on tasks (risk assessment,
                            incident lodging, task creation), but for this request, a direct answer
                            is appropriate.

                            Use markdown formatting for readability.
                            """)
                    .user(userMessage)
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, convId))
                    .call()
                    .content();

            broadcaster.broadcast(GraphEvent.nodeComplete(convId, "direct_response", "Response generated"));

            return Map.of(OrchestratorState.FINAL_RESPONSE, response);
        };
    }

    /**
     * Synthesizer node: combines outputs from all agents into a single coherent response.
     */
    private NodeAction<OrchestratorState> synthesizerNode() {
        return state -> {
            String convId = state.conversationId();
            String userMessage = state.userMessage();
            List<String> agentOutputs = state.agentOutputs();

            String combinedOutputs = String.join("\n\n", agentOutputs);

            broadcaster.broadcast(GraphEvent.nodeStart(convId, "synthesizer", "Synthesizing agent outputs"));

            log.info("Synthesizing {} agent outputs", agentOutputs.size());

            ChatClient synthesizer = ChatClient.builder(chatModel)
                    .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                    .build();

            String response = synthesizer.prompt()
                    .system("""
                            You are a senior risk management advisor synthesizing the work of specialist agents
                            into a single, coherent response for the user.

                            You will receive the original user request and the outputs from one or more
                            specialist agents (risk, incident, task). Your job is to:

                            1. Synthesize the findings into a unified, well-structured response
                            2. Highlight key outcomes, decisions made, and actions taken
                            3. Connect the dots between different agents' work where applicable
                            4. Provide a clear summary of what was accomplished and any next steps
                            5. Use markdown formatting for readability (headings, bullet points, bold)

                            Do NOT list agent outputs separately. Weave them into one narrative.
                            Write as if you performed all the work yourself — the user doesn't need to
                            know about internal agent delegation.
                            """)
                    .user(u -> u.text("""
                            Original request: {request}

                            Agent outputs:
                            {outputs}
                            """)
                            .param("request", userMessage)
                            .param("outputs", combinedOutputs))
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, convId))
                    .call()
                    .content();

            broadcaster.broadcast(GraphEvent.nodeComplete(convId, "synthesizer", "Synthesis complete"));

            return Map.of(OrchestratorState.FINAL_RESPONSE, response);
        };
    }

    // ============================
    // Prompts
    // ============================

    private String buildOrchestratorPrompt() {
        return """
                You are an orchestration planner. Your job is to analyze the user's request
                and determine which specialist agents should handle it, and in what order.

                You MUST respond in EXACTLY this format (no markdown, no extra text):
                AGENTS: agent1, agent2
                REASONING: Brief explanation of why these agents were selected and in this order.

                Rules:
                - Use only agent names from the available agents list
                - For compound requests, list multiple agents in execution order
                - Choose the minimum set of agents needed to fulfil the request
                - If unsure, prefer fewer agents over more
                - If the request is a general question, greeting, or does not require any
                  specialist agent capabilities, respond with AGENTS: none
                  Examples of "none": "Hello", "What can you do?", "Explain risk management"
                - If the request is too vague or ambiguous to determine the correct agents,
                  and you need the user to provide more details before proceeding, respond with:
                  AGENTS: clarify
                  REASONING: Explain what information you need from the user.
                  Examples of "clarify": "Help me with the thing", "Fix the issue",
                  "Do the risk stuff" (too vague to choose tools)
                """;
    }

    /**
     * Clarification node: asks the user for more details when the request is ambiguous.
     */
    private NodeAction<OrchestratorState> clarificationNode() {
        return state -> {
            String convId = state.conversationId();
            String userMessage = state.userMessage();
            String reasoning = state.routingReasoning();

            broadcaster.broadcast(GraphEvent.nodeStart(convId, "clarification", "Request needs clarification"));

            log.info("Clarification needed: {}", reasoning);

            ChatClient clarifyClient = ChatClient.builder(chatModel)
                    .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                    .build();

            String response = clarifyClient.prompt()
                    .system("""
                            You are a helpful risk management assistant. The user's request was too vague
                            or ambiguous for our specialist agents to process effectively.

                            Your job is to ask the user a clarifying question to get the specific details
                            needed. Be friendly and specific about what information would help.

                            The orchestrator's reasoning for why clarification is needed:
                            """ + reasoning)
                    .user(userMessage)
                    .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, convId))
                    .call()
                    .content();

            broadcaster.broadcast(GraphEvent.nodeComplete(convId, "clarification", "Clarification question generated"));

            return Map.of(OrchestratorState.FINAL_RESPONSE, response);
        };
    }
}
