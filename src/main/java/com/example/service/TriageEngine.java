package com.example.service;

import com.example.ai.TriageInvestigatorAiService;
import com.example.ai.TriageInvestigatorAiService.LlmDiagnosis;
import com.example.graph.PlaybookClient;
import com.example.mcp.McpToolClient;
import com.example.model.TriageModels.*;
import com.example.queue.TriageQueueProducer;
import com.example.state.RunStateStore;
import com.example.state.RunStateStore.RunState;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Stateless, event-driven Triage Execution Engine (JMS queues + H2 durable run state).
 *
 * Strictly focused on runtime execution (does NOT mutate or propose graph updates — see
 * {@link GraphProposalService} for decoupled playbook evolution):
 * - {@link #startRun(BreakEvent)} initializes durable state in H2 and enqueues the entry step on
 *   {@code triage-fast-queue}, returning immediately.
 * - {@link #executeFastStep(StepMessage)} executes ONE {@code MCP_TOOL} or {@code OUTCOME} step,
 *   saves state to H2, and enqueues the next hop.
 * - {@link #executeLlmStep(StepMessage)} invokes {@link TriageInvestigatorAiService} to diagnose
 *   a novel break and recommend an immediate outcome.
 */
@Singleton
@Requires(property = "kg.state.enabled", value = "true", defaultValue = "true")
public class TriageEngine {

    private static final Logger LOG = LoggerFactory.getLogger(TriageEngine.class);
    private static final int MAX_HOPS = 15;

    private final PlaybookClient playbook;
    private final RunStateStore stateStore;
    private final TriageQueueProducer queueProducer;
    private final McpToolClient mcpToolClient;
    private final SafeExpressionEvaluator evaluator;
    private final Optional<TriageInvestigatorAiService> aiService;
    private final JsonMapper jsonMapper;
    private final ProgressTracker progress;
    private final String modelName;

    public TriageEngine(
            PlaybookClient playbook,
            RunStateStore stateStore,
            TriageQueueProducer queueProducer,
            McpToolClient mcpToolClient,
            SafeExpressionEvaluator evaluator,
            Optional<TriageInvestigatorAiService> aiService,
            JsonMapper jsonMapper,
            ProgressTracker progress,
            @Value("${langchain4j.ollama.model-name:`qwen3.5:4b`}") String modelName) {
        this.playbook = playbook;
        this.stateStore = stateStore;
        this.queueProducer = queueProducer;
        this.mcpToolClient = mcpToolClient;
        this.evaluator = evaluator;
        this.aiService = aiService;
        this.jsonMapper = jsonMapper;
        this.progress = progress;
        this.modelName = modelName;
    }

    public RunResult startRun(BreakEvent rawEvent) {
        BreakEvent event = normalize(rawEvent);
        int playbookVersion = playbook.getPlaybookVersion();
        PlaybookStep entryStep = playbook.findEntryStep(event.breakType())
                .orElseThrow(() -> new IllegalArgumentException(
                        "No active ENTRY_STEP configured for breakType: " + event.breakType()));

        Map<String, Object> domainContext = playbook.getDomainContext(event.dataset(), event.field());
        Map<String, Object> initialContext = new LinkedHashMap<>();
        initialContext.put("event", toEventMap(event));
        initialContext.put("domain", domainContext);

        String runId = "run:" + UUID.randomUUID().toString().substring(0, 8);
        RunState state = stateStore.createRun(runId, playbookVersion, event, initialContext);

        LOG.info(
                "[CONTROL] Queued run {} (v{}) on {}.{} -> entry step '{}' ({})",
                runId,
                playbookVersion,
                event.dataset(),
                event.field(),
                entryStep.name(),
                TriageQueueProducer.FAST_QUEUE);
        enqueueStep(entryStep, new StepMessage(runId, entryStep.id(), playbookVersion));

        return toRunResult(state);
    }

    public Optional<RunResult> getRun(String runId) {
        return stateStore.findById(runId).map(this::toRunResult);
    }

    public void executeFastStep(StepMessage msg) {
        RunState state = stateStore.findById(msg.runId()).orElse(null);
        if (state == null || !"RUNNING".equals(state.status())) {
            return;
        }
        if (state.trace().size() >= MAX_HOPS) {
            completeRun(state, "MAX_HOPS_EXCEEDED", "Stopped after " + MAX_HOPS + " hops.");
            return;
        }

        PlaybookStep step = playbook.findStepById(msg.stepId())
                .orElseThrow(() -> new IllegalStateException("Step not found: " + msg.stepId()));

        long stepStart = System.nanoTime();
        int order = state.trace().size() + 1;

        if ("OUTCOME".equalsIgnoreCase(step.kind())) {
            long elapsed = elapsedMs(stepStart);
            String outcome = step.toolName();
            String summary = "Resolved deterministically via playbook v" + state.playbookVersion() + ": " + step.name();
            List<TraceStep> trace = new ArrayList<>(state.trace());
            trace.add(new TraceStep(
                    order,
                    step.id(),
                    step.name(),
                    step.kind(),
                    step.toolName(),
                    outcome,
                    summary,
                    elapsed,
                    safeJson(state.event()),
                    safeJson(Map.of("outcome", outcome, "playbookVersion", state.playbookVersion()))));

            RunState updated = withTrace(
                    state,
                    trace,
                    state.context(),
                    state.mcpCalls(),
                    state.llmCalls(),
                    state.lastToolStepId(),
                    state.lastMatchedExpr());
            completeRun(updated, outcome, summary);
            return;
        }

        if ("MCP_TOOL".equalsIgnoreCase(step.kind())) {
            try {
                progress.update("MCP", "[worker] Calling MCP tool '" + step.toolName() + "'...", order, 0);
                Map<String, Object> args = evaluator.renderArgs(step.argsTemplate(), state.context());
                Map<String, Object> toolOutput = mcpToolClient.callTool(step.toolName(), args);

                Map<String, Object> nextCtx = new LinkedHashMap<>(state.context());
                String saveKey = step.saveAs().isBlank() ? step.toolName() : step.saveAs();
                nextCtx.put(saveKey, toolOutput);

                List<PlaybookTransition> transitions = playbook.findActiveTransitions(step.id());
                PlaybookTransition matched = null;
                for (PlaybookTransition t : transitions) {
                    if (evaluator.evaluate(t.expr(), nextCtx)) {
                        matched = t;
                        break;
                    }
                }

                long elapsed = elapsedMs(stepStart);
                String matchedExpr = matched == null ? "NO_MATCH" : matched.expr();
                String detail = String.valueOf(toolOutput.getOrDefault("detail", toolOutput.toString()));

                List<TraceStep> trace = new ArrayList<>(state.trace());
                trace.add(new TraceStep(
                        order,
                        step.id(),
                        step.name(),
                        step.kind(),
                        step.toolName(),
                        matchedExpr,
                        detail,
                        elapsed,
                        safeJson(args),
                        safeJson(toolOutput)));

                RunState updated = withTrace(
                        state, trace, nextCtx, state.mcpCalls() + 1, state.llmCalls(), step.id(), matchedExpr);

                LOG.info(
                        "[WORKER] Run {} hop {}: MCP '{}' -> matched '{}' ({}ms)",
                        msg.runId(),
                        order,
                        step.toolName(),
                        matchedExpr,
                        elapsed);

                if (matched == null) {
                    completeRun(
                            updated,
                            "NO_MATCHING_TRANSITION",
                            "No ACTIVE NEXT edge matched after MCP tool '" + step.toolName() + "'.");
                } else {
                    stateStore.save(updated);
                    enqueueStep(
                            matched.target(),
                            new StepMessage(msg.runId(), matched.target().id(), msg.playbookVersion()));
                }
            } catch (Exception e) {
                LOG.error("[WORKER] MCP step '{}' failed on run {}: {}", step.name(), msg.runId(), e.getMessage(), e);
                completeRun(state, "STEP_ERROR", "Step '" + step.name() + "' failed: " + e.getMessage());
            }
            return;
        }

        if ("LLM".equalsIgnoreCase(step.kind())) {
            enqueueStep(step, msg);
        }
    }

    public void executeLlmStep(StepMessage msg) {
        RunState state = stateStore.findById(msg.runId()).orElse(null);
        if (state == null || !"RUNNING".equals(state.status())) {
            return;
        }
        PlaybookStep step = playbook.findStepById(msg.stepId())
                .orElseThrow(() -> new IllegalStateException("LLM step not found: " + msg.stepId()));

        long stepStart = System.nanoTime();
        int order = state.trace().size() + 1;

        try {
            progress.update(
                    "LLM",
                    "[worker] Novel break reached LLM node — asking LangChain4j (" + modelName + ") to diagnose...",
                    order,
                    0);
            TriageInvestigatorAiService investigator = aiService.orElseThrow(
                    () -> new IllegalStateException("TriageInvestigatorAiService bean is not enabled on this node"));

            List<McpToolDescriptor> liveTools = mcpToolClient.listTools();
            List<McpResourceDescriptor> liveResources = mcpToolClient.listResources();

            LlmDiagnosis diagnosis =
                    invokeDiagnoser(investigator, state.context(), state.trace(), liveTools, liveResources);

            long elapsed = elapsedMs(stepStart);
            List<TraceStep> trace = new ArrayList<>(state.trace());
            trace.add(new TraceStep(
                    order,
                    step.id(),
                    step.name(),
                    step.kind(),
                    step.toolName(),
                    diagnosis.recommendedOutcome(),
                    diagnosis.analysis(),
                    elapsed,
                    safeJson(Map.of("event", state.event())),
                    safeJson(diagnosis)));

            RunState updated = withTrace(
                    state,
                    trace,
                    state.context(),
                    state.mcpCalls(),
                    state.llmCalls() + 1,
                    state.lastToolStepId(),
                    state.lastMatchedExpr());
            completeRun(updated, diagnosis.recommendedOutcome(), diagnosis.analysis());
        } catch (Exception e) {
            LOG.error("[WORKER] LLM run {} failed: {}", msg.runId(), e.getMessage(), e);
            completeRun(state, "LLM_ERROR", "LLM diagnosis failed: " + e.getMessage());
        } finally {
            progress.clear(null);
        }
    }

    private void completeRun(RunState state, String outcome, String summary) {
        long totalElapsedMs = Math.max(1L, System.currentTimeMillis() - state.startedAtEpochMs());
        RunState done = new RunState(
                state.runId(),
                state.playbookVersion(),
                "COMPLETED",
                state.event(),
                state.context(),
                state.trace(),
                outcome,
                summary,
                state.llmCalls(),
                state.mcpCalls(),
                state.proposal(),
                state.lastToolStepId(),
                state.lastMatchedExpr(),
                state.startedAtEpochMs(),
                totalElapsedMs,
                state.createdAt());
        stateStore.save(done);

        playbook.recordBreakRunAudit(new RecordAuditRequest(
                done.event(),
                done.playbookVersion(),
                done.outcome(),
                done.llmCalls(),
                done.mcpCalls(),
                done.totalElapsedMs(),
                done.trace(),
                null));

        LOG.info(
                "[DONE] Run {} (v{}) -> outcome={} | mcpCalls={} | llmCalls={} | {}ms",
                done.runId(),
                done.playbookVersion(),
                done.outcome(),
                done.mcpCalls(),
                done.llmCalls(),
                done.totalElapsedMs());
    }

    private void enqueueStep(PlaybookStep target, StepMessage msg) {
        try {
            String json = jsonMapper.writeValueAsString(msg);
            if ("LLM".equalsIgnoreCase(target.kind())) {
                queueProducer.sendLlm(json);
            } else {
                queueProducer.sendFast(json);
            }
        } catch (Exception e) {
            throw new IllegalStateException("Failed to enqueue JMS step message: " + e.getMessage(), e);
        }
    }

    private LlmDiagnosis invokeDiagnoser(
            TriageInvestigatorAiService investigator,
            Map<String, Object> execContext,
            List<TraceStep> trace,
            List<McpToolDescriptor> liveTools,
            List<McpResourceDescriptor> liveResources) {
        try {
            String contextJson = jsonMapper.writeValueAsString(execContext);
            String traceJson = jsonMapper.writeValueAsString(trace);
            String mcpToolsJson = jsonMapper.writeValueAsString(liveTools);
            String mcpResourcesJson = jsonMapper.writeValueAsString(liveResources);
            String outcomesJson = jsonMapper.writeValueAsString(playbook.listActiveOutcomeSteps().stream()
                    .map(o -> Map.of("stepId", o.id(), "name", o.name(), "action", o.toolName()))
                    .toList());
            return investigator.diagnose(contextJson, traceJson, mcpToolsJson, mcpResourcesJson, outcomesJson);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("LangChain4j triage diagnosis failed: " + e.getMessage(), e);
        }
    }

    private RunResult toRunResult(RunState s) {
        String gremlinQuery = String.format(
                "g.V('break:%s').outE('ENTRY_STEP').has('status','ACTIVE').inV() // %d hops (v%d, %d MCP, %d LLM, %s)",
                s.event().breakType(), s.trace().size(), s.playbookVersion(), s.mcpCalls(), s.llmCalls(), s.status());
        return new RunResult(
                s.runId(),
                s.status(),
                s.playbookVersion(),
                s.event().breakType(),
                s.event().dataset(),
                s.event().field(),
                s.event().recordKey(),
                s.outcome(),
                s.summary(),
                s.llmCalls(),
                s.mcpCalls(),
                s.totalElapsedMs(),
                s.trace(),
                s.proposal(),
                gremlinQuery);
    }

    private static RunState withTrace(
            RunState s,
            List<TraceStep> trace,
            Map<String, Object> ctx,
            int mcpCalls,
            int llmCalls,
            String lastToolStepId,
            String lastMatchedExpr) {
        return new RunState(
                s.runId(),
                s.playbookVersion(),
                s.status(),
                s.event(),
                ctx,
                trace,
                s.outcome(),
                s.summary(),
                llmCalls,
                mcpCalls,
                s.proposal(),
                lastToolStepId,
                lastMatchedExpr,
                s.startedAtEpochMs(),
                s.totalElapsedMs(),
                s.createdAt());
    }

    private static Map<String, Object> toEventMap(BreakEvent e) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("breakType", e.breakType());
        map.put("dataset", e.dataset());
        map.put("field", e.field());
        map.put("recordKey", e.recordKey());
        map.put("stillNullInLatestSnapshot", e.stillNullInLatestSnapshot());
        map.put("refDataPresent", e.refDataPresent());
        map.put("internalCorruptionFlag", e.internalCorruptionFlag());
        map.put("upstreamFeedHealthy", e.upstreamFeedHealthy());
        map.put("maintenanceWindow", e.maintenanceWindow());
        map.put("notes", e.notes());
        return map;
    }

    private static BreakEvent normalize(BreakEvent e) {
        return new BreakEvent(
                e.breakType() == null || e.breakType().isBlank()
                        ? "NULL_VALUE"
                        : e.breakType().trim().toUpperCase(Locale.ROOT),
                e.dataset() == null || e.dataset().isBlank()
                        ? "orders"
                        : e.dataset().trim(),
                e.field() == null || e.field().isBlank()
                        ? "shipping_cost"
                        : e.field().trim(),
                e.recordKey() == null || e.recordKey().isBlank()
                        ? "ORD-90210"
                        : e.recordKey().trim(),
                e.stillNullInLatestSnapshot(),
                e.refDataPresent(),
                e.internalCorruptionFlag(),
                e.upstreamFeedHealthy(),
                e.maintenanceWindow(),
                e.notes() == null ? "" : e.notes().trim());
    }

    private String safeJson(Object value) {
        try {
            return jsonMapper.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
