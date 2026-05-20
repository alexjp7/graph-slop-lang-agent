# LLM Orchestration with LangGraph4j

A multi-agent LLM orchestration system built with **Spring Boot 4**, **Spring AI**, and **LangGraph4j**. User requests are routed through a compiled state-machine graph that selects specialist agents, executes them with domain-specific tools, and synthesizes a unified response — all with real-time SSE event streaming.

## Core Technologies

- **Java 21 / Spring Boot 4.0** — Application framework and dependency injection.
- **Spring AI 2.0 (OpenAI starter)** — Provides `ChatClient` / `ChatModel` abstractions and `@Tool`-annotated function calling. Configured to hit **OpenRouter** as an OpenAI-compatible backend.
- **LangGraph4j 1.8** — Java port of LangGraph. Supplies `StateGraph`, `CompiledGraph`, typed state channels, and conditional edge routing to model the orchestration workflow as a finite state machine.
- **AspectJ (AOP)** — Intercepts `@Tool` method calls at runtime to broadcast real-time `TOOL_CALL` events without touching tool implementations.
- **SSE (Server-Sent Events)** — Streams `GraphEvent` objects to clients so a UI can visualize node transitions, agent progress, and tool invocations as they happen.

## Architecture Overview

```
┌─────────────────────────────────────────────────────────────────┐
│  OrchestrationController  (/api/chat, /api/chat/async, SSE)    │
└────────────────────────────┬────────────────────────────────────┘
                             │
                  ┌──────────▼──────────┐
                  │ OrchestrationService │  invokes compiled graph
                  └──────────┬──────────┘
                             │
              ┌──────────────▼──────────────┐
              │   LangGraph4j CompiledGraph  │  (state machine)
              │                              │
              │  START                       │
              │    │                         │
              │    ▼                         │
              │  orchestrator ──┐            │
              │    │            │            │
              │    ▼            ▼            │
              │  agent_executor  direct_response / clarification
              │    │  ▲                      │
              │    │  │ (loop)               │
              │    ▼  │                      │
              │  synthesizer                 │
              │    │                         │
              │    ▼                         │
              │   END                        │
              └──────────────────────────────┘
                             │
          ┌──────────────────┼──────────────────┐
          ▼                  ▼                  ▼
     Risk Agent        Incident Agent      Task Agent
   (2 tools)            (3 tools)          (3 tools)
```

### Key Components

| Layer | Class | Role |
|---|---|---|
| API | `OrchestrationController` | REST + SSE endpoints for sync/async chat |
| Service | `OrchestrationService` | Seeds initial state and streams the graph to completion |
| Graph | `OrchestrationGraphConfig` | Defines nodes, edges, and conditional routing |
| State | `OrchestratorState` | Typed state bag carried through every node |
| Agents | `AgentRegistry` / `AgentInfo` | Catalog of specialist agents and their tools |
| Observability | `GraphEventBroadcaster` / `ToolCallAspect` | SSE event streaming and AOP tool-call interception |

## How LangGraph4j Powers the Workflow

### 1. State Definition (`OrchestratorState`)

LangGraph4j models workflows as a graph where **state flows through nodes**. `OrchestratorState` extends `AgentState` and declares a schema of typed channels:

```java
public static final Map<String, Channel<?>> SCHEMA = Map.ofEntries(
    Map.entry(CONVERSATION_ID,      Channels.base(() -> "")),
    Map.entry(USER_MESSAGE,         Channels.base(() -> "")),
    Map.entry(SELECTED_AGENTS,      Channels.base(() -> (Object) List.of())),
    Map.entry(ROUTING_REASONING,    Channels.base(() -> "")),
    Map.entry(NEEDS_CLARIFICATION,  Channels.base(() -> false)),
    Map.entry(CURRENT_AGENT_INDEX,  Channels.base(() -> 0)),
    Map.entry(AGENT_OUTPUTS,        Channels.appender(ArrayList::new)),
    Map.entry(FINAL_RESPONSE,       Channels.base(() -> ""))
);
```

- **`Channels.base()`** — Last-value-wins semantics. Each node can overwrite these keys.
- **`Channels.appender()`** — Accumulator semantics. `AGENT_OUTPUTS` appends each agent's result so the synthesizer receives all of them.

Every node receives the full state and returns a partial `Map<String, Object>` update — LangGraph4j merges it back according to channel rules.

### 2. Graph Construction (`OrchestrationGraphConfig`)

The `StateGraph` is built declaratively with five nodes and a mix of fixed and conditional edges:

```java
var graph = new StateGraph<>(OrchestratorState.SCHEMA, OrchestratorState::new)

    // Nodes
    .addNode("orchestrator",    node_async(orchestratorNode()))
    .addNode("agent_executor",  node_async(agentExecutorNode()))
    .addNode("direct_response", node_async(directResponseNode()))
    .addNode("clarification",   node_async(clarificationNode()))
    .addNode("synthesizer",     node_async(synthesizerNode()))

    // Edges
    .addEdge(START, "orchestrator")

    .addConditionalEdges("orchestrator", /* routing function */, Map.of(
        "agent_executor",  "agent_executor",
        "direct_response", "direct_response",
        "clarification",   "clarification"
    ))

    .addEdge("direct_response", END)
    .addEdge("clarification",   END)

    .addConditionalEdges("agent_executor", /* loop function */, Map.of(
        "agent_executor", "agent_executor",
        "synthesizer",    "synthesizer"
    ))

    .addEdge("synthesizer", END);

return graph.compile();
```

`graph.compile()` validates the graph structure and produces an immutable `CompiledGraph<OrchestratorState>` registered as a Spring bean.

### 3. Conditional Routing (the State Machine Transitions)

Two conditional edges encode the core decision logic:

**After `orchestrator`** — a three-way branch based on what the LLM planner decided:

```java
state -> {
    if (state.needsClarification()) return "clarification";
    if (state.selectedAgents().isEmpty()) return "direct_response";
    return "agent_executor";
}
```

**After `agent_executor`** — a self-loop that keeps executing agents until all are done:

```java
state -> {
    if (state.currentAgentIndex() < state.selectedAgents().size())
        return "agent_executor";   // loop back
    return "synthesizer";          // all done
}
```

This loop is driven by `CURRENT_AGENT_INDEX`, which the `agent_executor` node increments on each pass. LangGraph4j re-evaluates the edge function after every node execution, making the graph a true state machine where transitions depend on runtime state.

### 4. Node Implementations

Each node is a `NodeAction<OrchestratorState>` — a function that receives state and returns a partial state update:

- **`orchestrator`** — Sends the user message + agent catalog to the LLM. Parses the structured `AGENTS:` / `REASONING:` response to populate `SELECTED_AGENTS`, `ROUTING_REASONING`, and `NEEDS_CLARIFICATION`.
- **`agent_executor`** — Looks up the current agent by index from the registry, builds a `ChatClient` with the agent's system prompt and `@Tool` beans, calls the LLM, and appends the result to `AGENT_OUTPUTS`.
- **`direct_response`** — Handles simple queries that don't need specialist agents.
- **`clarification`** — Asks the user for more detail when the request is ambiguous.
- **`synthesizer`** — Combines all `AGENT_OUTPUTS` into a single coherent response via an LLM call.

### 5. Graph Execution

`OrchestrationService` invokes the compiled graph by streaming over node outputs:

```java
Map<String, Object> initialState = Map.of(
    OrchestratorState.CONVERSATION_ID, conversationId,
    OrchestratorState.USER_MESSAGE, userMessage
);

for (var nodeOutput : orchestrationGraph.stream(initialState)) {
    finalState = nodeOutput.state();
}
```

`stream()` yields a `NodeOutput` after each node completes, giving the service (and SSE subscribers) visibility into the graph's progression.

## Specialist Agents and Tools

Three domain agents are registered via `AgentConfiguration`:

**Risk Agent** — Risk assessment and research
- `RiskAssessmentTool` — gap analysis of controls vs. identified risks
- `RiskResearchTool` — research a risk topic with industry benchmarks

**Incident Agent** — Incident lifecycle management
- `LodgeIncidentTool` — create a new incident record
- `IncidentSimilarityTool` — find similar historical incidents
- `IncidentRootCauseTool` — perform root cause analysis

**Task Agent** — Task management
- `TaskCreationTool` — create tasks with title, description, due date
- `TaskAssignmentTool` — assign tasks to team members
- `TaskPrioritizationTool` — set priority with justification

All tools are Spring `@Component` beans with `@Tool`-annotated methods. The AOP `ToolCallAspect` intercepts every `@Tool` invocation to emit `TOOL_CALL` events via SSE, without any coupling between tools and the event system.

## Real-Time Event Streaming

`GraphEventBroadcaster` manages per-conversation SSE emitters. As the graph executes, nodes broadcast `GraphEvent` records (`NODE_START`, `ROUTING`, `AGENT_START`, `TOOL_CALL`, `AGENT_COMPLETE`, `NODE_COMPLETE`, `COMPLETE`, `ERROR`) so a frontend can render a live visualization of the state machine.

## API Endpoints

- **`POST /api/chat`** — Synchronous chat. Blocks until the graph completes and returns the final `OrchestrationResponse`.
- **`POST /api/chat/async`** — Starts async processing and returns a `conversationId` immediately.
- **`GET /api/graph/events/{conversationId}`** — SSE stream of `GraphEvent` objects for real-time progress.

### Example Request

```bash
curl -X POST http://localhost:8080/api/chat \
  -H "Content-Type: application/json" \
  -d '{"message": "Lodge an incident for a database outage and assess the risk"}'
```

## Running

1. Set your API key in `application.properties` or via environment variable:
   ```
   spring.ai.openai.api-key=${OPEN_ROUTER_API_KEY}
   ```
2. Build and run:
   ```bash
   mvn clean install
   mvn spring-boot:run
   ```
3. The server starts on `http://localhost:8080`.
