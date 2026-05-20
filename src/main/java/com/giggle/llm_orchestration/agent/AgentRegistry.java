package com.giggle.llm_orchestration.agent;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Registry that holds all available agents, indexed by name.
 * Used by the orchestrator to look up agents during graph execution.
 */
@Component
public class AgentRegistry {

    private final Map<String, AgentInfo> agents;

    public AgentRegistry(List<AgentInfo> agentList) {
        this.agents = agentList.stream()
                .collect(Collectors.toMap(AgentInfo::name, Function.identity()));
    }

    public Optional<AgentInfo> getAgent(String name) {
        return Optional.ofNullable(agents.get(name));
    }

    public List<AgentInfo> getAllAgents() {
        return List.copyOf(agents.values());
    }

    /**
     * Builds a summary of all agents for the orchestrator LLM prompt.
     */
    public String getAgentCatalog() {
        StringBuilder sb = new StringBuilder("Available Agents:\n\n");
        for (AgentInfo agent : agents.values()) {
            sb.append("- **").append(agent.name()).append("**: ")
              .append(agent.description()).append("\n");
        }
        return sb.toString();
    }
}
