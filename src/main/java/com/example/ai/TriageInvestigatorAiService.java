package com.example.ai;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.micronaut.langchain4j.annotation.AiService;

/**
 * Runtime-only Micronaut LangChain4j {@link AiService} for bounded {@code LLM} triage nodes.
 *
 * Strictly responsible for diagnosing a novel break and recommending an immediate outcome
 * (using read-only {@link TriageAgentTools} to inspect MCP tools/resources). Does NOT mutate
 * or propose changes to the playbook graph — see {@link GraphProposalAiService}.
 */
@AiService(tools = TriageAgentTools.class)
public interface TriageInvestigatorAiService {

    @SystemMessage("""
            You are a Data Quality Triage AI invoked when a data break falls through deterministic MCP_TOOL steps.

            You have two read-only investigation tools:
            - readMcpResource(uri): read operations runbooks or dataset schemas from AVAILABLE MCP RESOURCES.
            - callMcpTool(toolName, argumentsJson): live-call a read-only MCP tool from AVAILABLE MCP TOOLS to verify your hypothesis.

            Your ONLY job during live execution:
            1. Optionally read relevant MCP resources (e.g. runbooks) and/or call candidate MCP tools to verify the root cause.
            2. Recommend an immediate outcome action (pick ONE exact action name from AVAILABLE OUTCOME STEPS).
            3. Provide a concise 2-sentence root-cause analysis.
            """)
    @UserMessage("""
            BREAK EVENT & CONTEXT:
            {{contextJson}}

            TRACE SO FAR:
            {{traceJson}}

            AVAILABLE MCP TOOLS (discovered via MCP tools/list):
            {{mcpToolsJson}}

            AVAILABLE MCP RESOURCES (discovered via MCP resources/list):
            {{mcpResourcesJson}}

            AVAILABLE OUTCOME STEPS:
            {{outcomesJson}}
            """)
    LlmDiagnosis diagnose(
            @V("contextJson") String contextJson,
            @V("traceJson") String traceJson,
            @V("mcpToolsJson") String mcpToolsJson,
            @V("mcpResourcesJson") String mcpResourcesJson,
            @V("outcomesJson") String outcomesJson);

    record LlmDiagnosis(String recommendedOutcome, String analysis) {}
}
