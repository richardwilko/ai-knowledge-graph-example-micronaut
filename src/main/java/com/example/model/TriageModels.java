package com.example.model;

import io.micronaut.serde.annotation.Serdeable;
import java.util.List;
import java.util.Map;

public final class TriageModels {

    private TriageModels() {}

    @Serdeable
    public record BreakEvent(
            String breakType,
            String dataset,
            String field,
            String recordKey,
            boolean stillNullInLatestSnapshot,
            boolean refDataPresent,
            boolean internalCorruptionFlag,
            boolean upstreamFeedHealthy,
            boolean maintenanceWindow,
            String notes) {}

    @Serdeable
    public record GraphNode(
            String id,
            String label,
            String name,
            String kind,
            String toolName,
            String status,
            int version,
            Map<String, Object> properties) {}

    @Serdeable
    public record GraphEdge(
            String id,
            String source,
            String target,
            String label,
            String expr,
            int priority,
            String status,
            String proposalId) {}

    @Serdeable
    public record TriageGraphSnapshot(
            int playbookVersion, List<GraphNode> nodes, List<GraphEdge> edges, String gremlinQuery) {}

    @Serdeable
    public record TraceStep(
            int order,
            String stepId,
            String stepName,
            String kind,
            String toolName,
            String matchedExpr,
            String detail,
            long elapsedMs,
            String inputJson,
            String outputJson) {}

    @Serdeable
    public record ProposalView(
            String id,
            String status,
            String summary,
            String rationale,
            String fromStepId,
            String triggerExpr,
            String proposedStepId,
            String proposedStepName,
            String proposedStepKind,
            String proposedToolName,
            String proposedSaveAs,
            String proposedArgsTemplate,
            String successExpr,
            String successTargetStepId,
            String fallbackExpr,
            String fallbackTargetStepId,
            String createdAt) {}

    @Serdeable
    public record RunResult(
            String runId,
            String status,
            int playbookVersion,
            String breakType,
            String dataset,
            String field,
            String recordKey,
            String outcome,
            String summary,
            int llmCalls,
            int mcpCalls,
            long totalElapsedMs,
            List<TraceStep> trace,
            ProposalView proposal,
            String gremlinQuery) {}

    @Serdeable
    public record RunSummary(
            String runId,
            int playbookVersion,
            String breakType,
            String dataset,
            String field,
            String outcome,
            int llmCalls,
            int mcpCalls,
            long totalElapsedMs,
            String timestamp,
            List<String> visitedStepIds) {}

    @Serdeable
    public record McpToolDescriptor(String name, String description, List<String> parameters) {}

    @Serdeable
    public record McpResourceDescriptor(String uri, String name, String description, String mimeType) {}

    @Serdeable
    public record StepMessage(String runId, String stepId, int playbookVersion) {}

    @Serdeable
    public record PlaybookStep(
            String id,
            String name,
            String kind,
            String toolName,
            String argsTemplate,
            String saveAs,
            String status,
            int version) {}

    @Serdeable
    public record PlaybookTransition(String expr, int priority, PlaybookStep target) {}

    @Serdeable
    public record CreateProposalRequest(
            String summary,
            String rationale,
            String fromStepId,
            String triggerExpr,
            String proposedStepName,
            String proposedToolName,
            String proposedSaveAs,
            String proposedArgsTemplate,
            String successExpr,
            String successTargetStepId,
            String fallbackExpr,
            String fallbackTargetStepId) {}

    @Serdeable
    public record RecordAuditRequest(
            BreakEvent event,
            int playbookVersion,
            String outcome,
            int llmCalls,
            int mcpCalls,
            long totalElapsedMs,
            List<TraceStep> trace,
            String proposalId) {}

    @Serdeable
    public record StatusView(
            String graphMode,
            String graphEngine,
            String mcpServerUrl,
            String llmProvider,
            boolean llmAvailable,
            String llmHint,
            int playbookVersion,
            long activeSteps,
            long proposedSteps,
            long totalRuns,
            long pendingProposals) {}
}
