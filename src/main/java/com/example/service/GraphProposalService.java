package com.example.service;

import com.example.ai.GraphProposalAiService;
import com.example.ai.GraphProposalAiService.GraphUpdateProposal;
import com.example.graph.PlaybookClient;
import com.example.graph.TriageGraphRepository;
import com.example.mcp.McpToolClient;
import com.example.model.TriageModels.*;
import com.example.state.RunStateStore;
import com.example.state.RunStateStore.RunState;
import io.micronaut.context.annotation.Requires;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Playbook Evolution service, completely decoupled from live break execution.
 *
 * Runs a 3-stage Validation & Self-Correction Loop (up to {@code MAX_ATTEMPTS}) before
 * presenting any AI proposal to a human reviewer:
 * 1. Static schema checks (MCP tool exists, argsTemplate is valid JSON matching tool params,
 *    Google CEL expression compiles, target step exists).
 * 2. Live read-only MCP dry-run replay against the triggering {@code BreakRun}'s context,
 *    verifying that the CEL predicate actually evaluates to {@code true}.
 * 3. Self-correction retry: feeds the exact validation/dry-run error back to
 *    {@link GraphProposalAiService} so the LLM fixes its own proposal automatically.
 */
@Singleton
@Requires(property = "kg.state.enabled", value = "true", defaultValue = "true")
public class GraphProposalService {

    private static final Logger LOG = LoggerFactory.getLogger(GraphProposalService.class);
    private static final int MAX_ATTEMPTS = 3;

    private final RunStateStore stateStore;
    private final PlaybookClient playbook;
    private final McpToolClient mcpToolClient;
    private final SafeExpressionEvaluator evaluator;
    private final GraphProposalAiService proposalAiService;
    private final JsonMapper jsonMapper;
    private final ProgressTracker progress;

    public GraphProposalService(
            RunStateStore stateStore,
            PlaybookClient playbook,
            McpToolClient mcpToolClient,
            SafeExpressionEvaluator evaluator,
            GraphProposalAiService proposalAiService,
            JsonMapper jsonMapper,
            ProgressTracker progress) {
        this.stateStore = stateStore;
        this.playbook = playbook;
        this.mcpToolClient = mcpToolClient;
        this.evaluator = evaluator;
        this.proposalAiService = proposalAiService;
        this.jsonMapper = jsonMapper;
        this.progress = progress;
    }

    public ProposalView generateProposalForRun(String runId) {
        RunState state =
                stateStore.findById(runId).orElseThrow(() -> new IllegalArgumentException("Run not found: " + runId));

        if (!"COMPLETED".equals(state.status())) {
            throw new IllegalStateException("Run " + runId + " is not completed yet (status=" + state.status() + ").");
        }
        if (state.lastToolStepId() == null || state.lastToolStepId().isBlank()) {
            throw new IllegalStateException(
                    "Run " + runId + " has no preceding deterministic MCP_TOOL step to attach a proposal to.");
        }

        try {
            List<McpToolDescriptor> liveTools = mcpToolClient.listTools();
            List<McpResourceDescriptor> liveResources = mcpToolClient.listResources();
            List<PlaybookStep> activeOutcomes = playbook.listActiveOutcomeSteps();
            String triggerExpr = state.lastMatchedExpr() == null ? "default" : state.lastMatchedExpr();

            String contextJson = jsonMapper.writeValueAsString(state.context());
            String traceJson = jsonMapper.writeValueAsString(state.trace());
            String mcpToolsJson = jsonMapper.writeValueAsString(liveTools);
            String mcpResourcesJson = jsonMapper.writeValueAsString(liveResources);
            String outcomesJson = jsonMapper.writeValueAsString(activeOutcomes.stream()
                    .map(o -> Map.of("stepId", o.id(), "name", o.name(), "action", o.toolName()))
                    .toList());

            String validationFeedback = "";
            String lastError = "Proposal failed validation.";

            for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
                progress.update(
                        "PROPOSAL",
                        attempt == 1
                                ? "Generating & dry-run validating proposal for " + runId + "..."
                                : "Self-correcting proposal (attempt " + attempt + "/" + MAX_ATTEMPTS + ")...",
                        attempt,
                        MAX_ATTEMPTS);

                GraphUpdateProposal aiProposal = proposalAiService.proposeUpdate(
                        state.lastToolStepId(),
                        triggerExpr,
                        state.outcome(),
                        state.summary(),
                        contextJson,
                        traceJson,
                        mcpToolsJson,
                        mcpResourcesJson,
                        outcomesJson,
                        validationFeedback);

                if (!aiProposal.hasProposal()) {
                    throw new IllegalStateException(
                            "AI determined no deterministic MCP_TOOL automation applies for run " + runId + ".");
                }

                ValidationOutcome validation = validateAndDryRun(aiProposal, state, liveTools, activeOutcomes);
                if (validation.valid()) {
                    String verifiedRationale = aiProposal.proposalRationale()
                            + "\n\n[Verified ✓ on attempt "
                            + attempt
                            + "/"
                            + MAX_ATTEMPTS
                            + ": live MCP dry-run returned "
                            + validation.dryRunOutputJson()
                            + " and CEL '"
                            + aiProposal.successExpr()
                            + "' evaluated to true]";

                    ProposalView created = playbook.createProposal(new CreateProposalRequest(
                            aiProposal.proposalSummary(),
                            verifiedRationale,
                            state.lastToolStepId(),
                            triggerExpr,
                            aiProposal.proposedStepName(),
                            aiProposal.proposedToolName(),
                            validation.saveAs(),
                            validation.argsTemplate(),
                            aiProposal.successExpr(),
                            validation.targetStepId(),
                            aiProposal.fallbackExpr() == null
                                            || aiProposal.fallbackExpr().isBlank()
                                    ? "default"
                                    : aiProposal.fallbackExpr(),
                            TriageGraphRepository.STEP_LLM_INVESTIGATE));

                    RunState updated = new RunState(
                            state.runId(),
                            state.playbookVersion(),
                            state.status(),
                            state.event(),
                            state.context(),
                            state.trace(),
                            state.outcome(),
                            state.summary(),
                            state.llmCalls(),
                            state.mcpCalls(),
                            created,
                            state.lastToolStepId(),
                            state.lastMatchedExpr(),
                            state.startedAtEpochMs(),
                            state.totalElapsedMs(),
                            state.createdAt());
                    stateStore.save(updated);

                    LOG.info(
                            "[PROPOSAL] Verified & created {} on attempt {}/{} -> MCP '{}' ({})",
                            created.id(),
                            attempt,
                            MAX_ATTEMPTS,
                            created.proposedToolName(),
                            created.successExpr());
                    return created;
                }

                lastError = validation.error();
                validationFeedback = "Attempt " + attempt + " failed validation: " + lastError
                        + " Please fix this exact issue and return a valid proposal.";
                LOG.warn(
                        "[PROPOSAL] Attempt {}/{} failed validation for {}: {}",
                        attempt,
                        MAX_ATTEMPTS,
                        runId,
                        lastError);
            }

            throw new IllegalStateException("AI could not produce a valid proposal after " + MAX_ATTEMPTS
                    + " attempts. Last error: " + lastError);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to generate graph proposal for run " + runId + ": " + e.getMessage(), e);
        } finally {
            progress.clear(null);
        }
    }

    @SuppressWarnings("unchecked")
    private ValidationOutcome validateAndDryRun(
            GraphUpdateProposal p,
            RunState state,
            List<McpToolDescriptor> liveTools,
            List<PlaybookStep> activeOutcomes) {

        // 1. Check MCP tool exists
        McpToolDescriptor tool = liveTools.stream()
                .filter(t -> t.name().equals(p.proposedToolName()))
                .findFirst()
                .orElse(null);
        if (tool == null) {
            return ValidationOutcome.fail("Unknown MCP tool '" + p.proposedToolName() + "'. Valid tools: "
                    + liveTools.stream().map(McpToolDescriptor::name).toList());
        }

        // 2. Check target outcome step exists
        String targetStepId = p.successTargetStepId();
        boolean validTarget = activeOutcomes.stream().anyMatch(o -> o.id().equals(targetStepId));
        if (!validTarget) {
            return ValidationOutcome.fail("Unknown successTargetStepId '" + targetStepId + "'. Valid outcome stepIds: "
                    + activeOutcomes.stream().map(PlaybookStep::id).toList());
        }

        // 3. Sanitize & validate argsTemplate JSON + parameter keys
        String sanitizedTemplate = normalizeArgsTemplate(p.proposedArgsTemplate(), tool);
        Map<String, Object> renderedArgs;
        try {
            renderedArgs = evaluator.renderArgs(sanitizedTemplate, state.context());
        } catch (Exception e) {
            return ValidationOutcome.fail("argsTemplate failed to parse/render: " + e.getMessage());
        }
        for (String param : tool.parameters()) {
            if (!renderedArgs.containsKey(param) || renderedArgs.get(param) == null) {
                return ValidationOutcome.fail("argsTemplate is missing or resolved null for required MCP parameter '"
                        + param
                        + "'. Tool parameters are "
                        + tool.parameters());
            }
        }

        // 4. Compile-check Google CEL expression
        String saveAs = (p.proposedSaveAs() == null || p.proposedSaveAs().isBlank())
                ? "toolResult"
                : p.proposedSaveAs().trim();
        Set<String> expectedVars = new LinkedHashSet<>(state.context().keySet());
        expectedVars.add(saveAs);
        if (!evaluator.isValidExpression(p.successExpr(), expectedVars)) {
            return ValidationOutcome.fail("Invalid Google CEL syntax in successExpr '" + p.successExpr()
                    + "' with variables " + expectedVars);
        }

        // 5. Live read-only MCP dry-run replay against triggering BreakRun context
        Map<String, Object> dryRunOutput;
        String dryRunOutputJson;
        try {
            dryRunOutput = mcpToolClient.callTool(tool.name(), renderedArgs);
            dryRunOutputJson = jsonMapper.writeValueAsString(dryRunOutput);
        } catch (Exception e) {
            return ValidationOutcome.fail("Live MCP dry-run call to '" + tool.name() + "' with args " + renderedArgs
                    + " failed: " + e.getMessage());
        }

        Map<String, Object> dryRunCtx = new LinkedHashMap<>(state.context());
        dryRunCtx.put(saveAs, dryRunOutput);
        boolean matched = evaluator.evaluate(p.successExpr(), dryRunCtx);
        if (!matched) {
            return ValidationOutcome.fail("Dry-run replay failed: MCP tool '"
                    + tool.name()
                    + "' returned "
                    + dryRunOutputJson
                    + " (saved as '"
                    + saveAs
                    + "'), so your CEL expression '"
                    + p.successExpr()
                    + "' evaluated to FALSE instead of TRUE.");
        }

        return ValidationOutcome.ok(saveAs, sanitizedTemplate, targetStepId, dryRunOutputJson);
    }

    private String normalizeArgsTemplate(String rawTemplate, McpToolDescriptor tool) {
        if (rawTemplate != null && rawTemplate.trim().startsWith("{")) {
            String sanitized = evaluator.sanitizeArgsTemplate(rawTemplate);
            try {
                jsonMapper.readValue(sanitized, Map.class);
                return sanitized;
            } catch (Exception ignored) {
            }
        }
        Map<String, String> autoMap = new LinkedHashMap<>();
        for (String param : tool.parameters()) {
            autoMap.put(param, "${event." + param + "}");
        }
        try {
            return jsonMapper.writeValueAsString(autoMap);
        } catch (Exception e) {
            return "{}";
        }
    }

    private record ValidationOutcome(
            boolean valid,
            String error,
            String saveAs,
            String argsTemplate,
            String targetStepId,
            String dryRunOutputJson) {
        static ValidationOutcome ok(String saveAs, String argsTemplate, String targetStepId, String dryRunOutputJson) {
            return new ValidationOutcome(true, null, saveAs, argsTemplate, targetStepId, dryRunOutputJson);
        }

        static ValidationOutcome fail(String error) {
            return new ValidationOutcome(false, error, null, null, null, null);
        }
    }
}
