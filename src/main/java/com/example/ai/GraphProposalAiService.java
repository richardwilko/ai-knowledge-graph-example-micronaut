package com.example.ai;

import dev.langchain4j.service.SystemMessage;
import dev.langchain4j.service.UserMessage;
import dev.langchain4j.service.V;
import io.micronaut.langchain4j.annotation.AiService;

/**
 * Offline / on-demand Micronaut LangChain4j {@link AiService} for Playbook Evolution.
 *
 * Completely decoupled from live break execution: analyzes a completed {@code BreakRun}
 * that fell through to the {@code LLM} node and proposes a deterministic {@code MCP_TOOL}
 * vertex + Google CEL edge expression for human review and approval.
 */
@AiService
public interface GraphProposalAiService {

    @SystemMessage("""
            You are a Playbook Evolution AI helping engineers automate recurring data-quality triage.
            You are reviewing a COMPLETED data break run that fell through deterministic MCP_TOOL steps
            and had to be resolved by an LLM node.

            Your job:
            Propose a pure data-driven graph update that inserts ONE deterministic MCP_TOOL step after
            LAST STEP ID (replacing its trigger edge) using ONE of the tools from AVAILABLE MCP TOOLS,
            so future breaks of this type resolve deterministically with 0 LLM calls.

            Rules:
            - Set hasProposal=true whenever one of the AVAILABLE MCP TOOLS can detect this root cause.
            - proposedToolName MUST be an exact tool name from AVAILABLE MCP TOOLS.
            - proposedSaveAs should be a short camelCase key like "feedCheck" or "maintCheck".
            - proposedArgsTemplate MUST be a valid JSON object string mapping that tool's exact parameter names
              to placeholders like "${event.dataset}", "${event.upstreamFeedHealthy}", "${event.maintenanceWindow}".
            - successExpr MUST be a valid Google CEL boolean expression referencing proposedSaveAs fields, e.g.
              "feedCheck.healthy == false" or "maintCheck.inMaintenance == true".
            - successTargetStepId MUST be an exact stepId from AVAILABLE OUTCOME STEPS.
            - fallbackExpr should be "default".
            """)
    @UserMessage("""
            LAST DETERMINISTIC STEP ID: {{lastStepId}}
            TRIGGER EDGE EXPR: {{triggerExpr}}
            COMPLETED RUN OUTCOME: {{outcome}}
            COMPLETED RUN ANALYSIS: {{analysis}}

            BREAK EVENT & EXECUTION CONTEXT:
            {{contextJson}}

            EXECUTION TRACE:
            {{traceJson}}

            AVAILABLE MCP TOOLS (discovered via MCP tools/list):
            {{mcpToolsJson}}

            AVAILABLE MCP RESOURCES (discovered via MCP resources/list):
            {{mcpResourcesJson}}

            AVAILABLE OUTCOME STEPS:
            {{outcomesJson}}

            PREVIOUS VALIDATION FEEDBACK (empty on first attempt; if non-empty, fix this exact error):
            {{validationFeedback}}
            """)
    GraphUpdateProposal proposeUpdate(
            @V("lastStepId") String lastStepId,
            @V("triggerExpr") String triggerExpr,
            @V("outcome") String outcome,
            @V("analysis") String analysis,
            @V("contextJson") String contextJson,
            @V("traceJson") String traceJson,
            @V("mcpToolsJson") String mcpToolsJson,
            @V("mcpResourcesJson") String mcpResourcesJson,
            @V("outcomesJson") String outcomesJson,
            @V("validationFeedback") String validationFeedback);

    record GraphUpdateProposal(
            boolean hasProposal,
            String proposalSummary,
            String proposalRationale,
            String proposedStepName,
            String proposedToolName,
            String proposedSaveAs,
            String proposedArgsTemplate,
            String successExpr,
            String successTargetStepId,
            String fallbackExpr) {}
}
