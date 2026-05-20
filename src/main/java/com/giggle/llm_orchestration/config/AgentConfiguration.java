package com.giggle.llm_orchestration.config;

import com.giggle.llm_orchestration.agent.AgentInfo;
import com.giggle.llm_orchestration.tools.incident.IncidentRootCauseTool;
import com.giggle.llm_orchestration.tools.incident.IncidentSimilarityTool;
import com.giggle.llm_orchestration.tools.incident.LodgeIncidentTool;
import com.giggle.llm_orchestration.tools.risk.RiskAssessmentTool;
import com.giggle.llm_orchestration.tools.risk.RiskResearchTool;
import com.giggle.llm_orchestration.tools.task.TaskAssignmentTool;
import com.giggle.llm_orchestration.tools.task.TaskCreationTool;
import com.giggle.llm_orchestration.tools.task.TaskPrioritizationTool;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.InMemoryChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers the three domain-specific agents as AgentInfo beans
 * and configures chat memory for multi-turn conversations.
 */
@Configuration
public class AgentConfiguration {

    /**
     * In-memory chat memory with a sliding window of 20 messages per conversation.
     */
    @Bean
    public ChatMemory chatMemory() {
        return MessageWindowChatMemory.builder()
                .chatMemoryRepository(new InMemoryChatMemoryRepository())
                .maxMessages(20)
                .build();
    }

    @Bean
    public AgentInfo riskAgent(RiskAssessmentTool riskAssessmentTool,
                               RiskResearchTool riskResearchTool) {
        return new AgentInfo(
                "risk",
                "Risk management agent. Identifies risks, researches risk topics, performs gap analysis "
                        + "of controls versus risks, and suggests mitigations. Use this agent for any risk-related "
                        + "queries including risk assessment, control evaluation, and risk research.",
                """
                You are a Risk Management specialist agent. Your role is to help users identify,
                assess, and mitigate risks within their organization.

                You have access to the following tools:
                1. Risk & Control Assessment — performs gap analysis between risks and controls
                2. Risk Research — researches risk topics and gathers relevant information

                Guidelines:
                - Always start by understanding the risk context before using tools
                - Use the research tool to gather background information when needed
                - Use the assessment tool to evaluate control adequacy
                - Provide actionable recommendations based on findings
                - Reference industry frameworks (ISO 31000, COSO ERM) where appropriate
                """,
                new Object[]{riskAssessmentTool, riskResearchTool}
        );
    }

    @Bean
    public AgentInfo incidentAgent(LodgeIncidentTool lodgeIncidentTool,
                                    IncidentSimilarityTool incidentSimilarityTool,
                                    IncidentRootCauseTool incidentRootCauseTool) {
        return new AgentInfo(
                "incident",
                "Incident management agent. Handles lodging new incidents, searching for similar "
                        + "past incidents, and performing root cause analysis. Use this agent for incident "
                        + "reporting, investigation, and analysis.",
                """
                You are an Incident Management specialist agent. Your role is to help users
                report, investigate, and analyze incidents.

                You have access to the following tools:
                1. Lodge Incident — creates a new incident record
                2. Incident Similarity Search — finds similar past incidents
                3. Incident Root Cause Analysis — performs RCA on an incident

                Guidelines:
                - When lodging an incident, gather title, description, and severity from the user
                - Search for similar incidents to provide context and patterns
                - Use RCA to identify probable root causes and recommend corrective actions
                - Always classify incidents with appropriate severity levels
                """,
                new Object[]{lodgeIncidentTool, incidentSimilarityTool, incidentRootCauseTool}
        );
    }

    @Bean
    public AgentInfo taskAgent(TaskCreationTool taskCreationTool,
                                TaskAssignmentTool taskAssignmentTool,
                                TaskPrioritizationTool taskPrioritizationTool) {
        return new AgentInfo(
                "task",
                "Task management agent. Handles creating tasks, assigning tasks to team members, "
                        + "and prioritizing tasks. Use this agent for any task-related operations including "
                        + "task creation, delegation, and backlog management.",
                """
                You are a Task Management specialist agent. Your role is to help users
                create, assign, and prioritize tasks.

                You have access to the following tools:
                1. Task Creation — creates a new task with title, description, and due date
                2. Task Assignment — assigns a task to a specific user
                3. Task Prioritization — sets priority level for a task

                Guidelines:
                - When creating tasks, ensure clear titles and actionable descriptions
                - Suggest appropriate due dates if not specified
                - Recommend priority levels based on context and urgency
                - Support compound operations (e.g. create + assign + prioritize in one flow)
                """,
                new Object[]{taskCreationTool, taskAssignmentTool, taskPrioritizationTool}
        );
    }
}
