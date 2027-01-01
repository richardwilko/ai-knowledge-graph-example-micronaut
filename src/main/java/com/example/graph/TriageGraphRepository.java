package com.example.graph;

import com.example.model.TriageModels.*;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.time.Instant;
import java.util.*;
import org.apache.tinkerpop.gremlin.process.traversal.P;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.GraphTraversalSource;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.__;
import org.apache.tinkerpop.gremlin.structure.Edge;
import org.apache.tinkerpop.gremlin.structure.T;
import org.apache.tinkerpop.gremlin.structure.Vertex;
import org.apache.tinkerpop.gremlin.structure.VertexProperty;

/**
 * AWS Neptune-compatible Apache TinkerPop 3.7 repository for the Data Break Triage Knowledge Graph.
 *
 * Schema:
 * - Vertices:
 *   - Meta       { id: "meta:playbook", playbookVersion }
 *   - BreakType  { id: "break:NULL_VALUE", name, description }
 *   - Step       { id, name, kind (MCP_TOOL|LLM|OUTCOME), toolName, argsTemplate, saveAs, status (ACTIVE|PROPOSED|ARCHIVED), version, proposalId }
 *   - Dataset    { id, name, ownerTeam }
 *   - Field      { id, name, nullable, refTable }
 *   - BreakRun   { id, breakType, dataset, field, recordKey, outcome, llmCalls, mcpCalls, playbookVersion, totalElapsedMs, timestamp }
 *   - Proposal   { id, status (PENDING|APPROVED|REJECTED), summary, rationale, ... }
 * - Edges:
 *   - BreakType -[:ENTRY_STEP { status }]-> Step
 *   - Step      -[:NEXT { expr, priority, status, proposalId }]-> Step
 *   - Dataset   -[:HAS_FIELD]-> Field
 *   - Field     -[:DEPENDS_ON]-> Dataset
 *   - BreakRun  -[:VISITED { order, matchedExpr, elapsedMs }]-> Step
 *   - BreakRun  -[:CREATED_PROPOSAL]-> Proposal
 */
@Singleton
@Requires(property = "kg.role.control", value = "true", defaultValue = "true")
public class TriageGraphRepository {

    public static final String LABEL_META = "Meta";
    public static final String LABEL_BREAK_TYPE = "BreakType";
    public static final String LABEL_STEP = "Step";
    public static final String LABEL_DATASET = "Dataset";
    public static final String LABEL_FIELD = "Field";
    public static final String LABEL_BREAK_RUN = "BreakRun";
    public static final String LABEL_PROPOSAL = "Proposal";

    public static final String EDGE_ENTRY_STEP = "ENTRY_STEP";
    public static final String EDGE_NEXT = "NEXT";
    public static final String EDGE_HAS_FIELD = "HAS_FIELD";
    public static final String EDGE_DEPENDS_ON = "DEPENDS_ON";
    public static final String EDGE_VISITED = "VISITED";
    public static final String EDGE_CREATED_PROPOSAL = "CREATED_PROPOSAL";

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_PROPOSED = "PROPOSED";
    public static final String STATUS_ARCHIVED = "ARCHIVED";

    public static final String META_ID = "meta:playbook";
    public static final String STEP_LLM_INVESTIGATE = "step:llm-investigate";

    private final GraphTraversalSource g;
    private final GraphFactory graphFactory;

    public TriageGraphRepository(GraphTraversalSource g, GraphFactory graphFactory) {
        this.g = g;
        this.graphFactory = graphFactory;
    }

    public boolean isInitialized() {
        return g.V(META_ID).hasNext();
    }

    public synchronized void clearAll() {
        g.V().drop().iterate();
    }

    public synchronized void initPlaybookMeta(int version) {
        g.addV(LABEL_META)
                .property(T.id, META_ID)
                .property(VertexProperty.Cardinality.single, "playbookVersion", version)
                .iterate();
    }

    public synchronized void addBreakType(String id, String name, String description) {
        g.addV(LABEL_BREAK_TYPE)
                .property(T.id, id)
                .property(VertexProperty.Cardinality.single, "name", name)
                .property(VertexProperty.Cardinality.single, "description", description)
                .iterate();
    }

    public synchronized void addStep(
            String id,
            String name,
            String kind,
            String toolName,
            String argsTemplate,
            String saveAs,
            String status,
            int version,
            String proposalId) {
        g.addV(LABEL_STEP)
                .property(T.id, id)
                .property(VertexProperty.Cardinality.single, "name", name)
                .property(VertexProperty.Cardinality.single, "kind", kind)
                .property(VertexProperty.Cardinality.single, "toolName", toolName == null ? "" : toolName)
                .property(VertexProperty.Cardinality.single, "argsTemplate", argsTemplate == null ? "" : argsTemplate)
                .property(VertexProperty.Cardinality.single, "saveAs", saveAs == null ? "" : saveAs)
                .property(VertexProperty.Cardinality.single, "status", status)
                .property(VertexProperty.Cardinality.single, "version", version)
                .property(VertexProperty.Cardinality.single, "proposalId", proposalId == null ? "" : proposalId)
                .iterate();
    }

    public synchronized void addEntryStepEdge(String breakTypeId, String stepId, String status) {
        g.V(breakTypeId)
                .addE(EDGE_ENTRY_STEP)
                .to(__.V(stepId))
                .property("status", status)
                .iterate();
    }

    public synchronized void addNextEdge(
            String fromId, String toId, String expr, int priority, String status, String proposalId) {
        g.V(fromId)
                .addE(EDGE_NEXT)
                .to(__.V(toId))
                .property("expr", expr)
                .property("priority", priority)
                .property("status", status)
                .property("proposalId", proposalId == null ? "" : proposalId)
                .iterate();
    }

    public synchronized void addDataset(String id, String name, String ownerTeam) {
        g.addV(LABEL_DATASET)
                .property(T.id, id)
                .property(VertexProperty.Cardinality.single, "name", name)
                .property(VertexProperty.Cardinality.single, "ownerTeam", ownerTeam)
                .iterate();
    }

    public synchronized void addField(String id, String name, boolean nullable, String refTable) {
        g.addV(LABEL_FIELD)
                .property(T.id, id)
                .property(VertexProperty.Cardinality.single, "name", name)
                .property(VertexProperty.Cardinality.single, "nullable", nullable)
                .property(VertexProperty.Cardinality.single, "refTable", refTable)
                .iterate();
    }

    public synchronized void linkDatasetField(String datasetId, String fieldId) {
        g.V(datasetId).addE(EDGE_HAS_FIELD).to(__.V(fieldId)).iterate();
    }

    public synchronized void linkFieldDependsOn(String fieldId, String datasetId) {
        g.V(fieldId).addE(EDGE_DEPENDS_ON).to(__.V(datasetId)).iterate();
    }

    public synchronized void persist() {
        graphFactory.saveIfEmbedded();
    }

    public int getPlaybookVersion() {
        return g.V(META_ID).tryNext().map(v -> intProp(v, "playbookVersion", 1)).orElse(1);
    }

    public Optional<StepRecord> findEntryStep(String breakType) {
        String breakId = "break:" + breakType.trim().toUpperCase(Locale.ROOT);
        return g.V(breakId)
                .outE(EDGE_ENTRY_STEP)
                .has("status", STATUS_ACTIVE)
                .inV()
                .has("status", STATUS_ACTIVE)
                .tryNext()
                .map(this::toStepRecord);
    }

    /**
     * Returns all ACTIVE outgoing {@code NEXT} transitions ordered by ascending {@code priority}
     * (so specific predicates run before {@code default}).
     */
    public List<NextTransition> findActiveTransitions(String currentStepId) {
        return g.V(currentStepId).outE(EDGE_NEXT).has("status", STATUS_ACTIVE).toList().stream()
                .filter(e -> STATUS_ACTIVE.equals(stringProp(e.inVertex(), "status")))
                .sorted(Comparator.comparingInt(e -> intEdgeProp(e, "priority", 100)))
                .map(e -> new NextTransition(
                        edgeProp(e, "expr"), intEdgeProp(e, "priority", 100), toStepRecord(e.inVertex())))
                .toList();
    }

    public Optional<StepRecord> findStepById(String stepId) {
        return g.V(stepId).hasLabel(LABEL_STEP).tryNext().map(this::toStepRecord);
    }

    public List<StepRecord> listActiveOutcomeSteps() {
        return g.V().hasLabel(LABEL_STEP).has("kind", "OUTCOME").has("status", STATUS_ACTIVE).toList().stream()
                .map(this::toStepRecord)
                .toList();
    }

    public Map<String, Object> getDomainContext(String dataset, String field) {
        Map<String, Object> ctx = new LinkedHashMap<>();
        String dsId = "ds:" + (dataset == null ? "" : dataset.trim().toLowerCase(Locale.ROOT));
        String fieldId = "field:" + (dataset == null ? "" : dataset.trim().toLowerCase(Locale.ROOT)) + "."
                + (field == null ? "" : field.trim().toLowerCase(Locale.ROOT));

        g.V(dsId).tryNext().ifPresent(v -> {
            ctx.put("dataset", stringProp(v, "name"));
            ctx.put("datasetOwnerTeam", stringProp(v, "ownerTeam"));
        });
        g.V(fieldId).tryNext().ifPresent(v -> {
            ctx.put("field", stringProp(v, "name"));
            ctx.put("refTable", stringProp(v, "refTable"));
        });

        List<String> refOwners = g.V(fieldId).out(EDGE_DEPENDS_ON).toList().stream()
                .map(v -> stringProp(v, "name") + " (owned by " + stringProp(v, "ownerTeam") + ")")
                .toList();
        if (!refOwners.isEmpty()) {
            ctx.put("referenceDependencies", refOwners);
        }

        List<String> recentOutcomes =
                g.V().hasLabel(LABEL_BREAK_RUN).has("field", field == null ? "" : field).limit(5).toList().stream()
                        .map(v -> stringProp(v, "outcome") + " (v" + intProp(v, "playbookVersion", 1) + ")")
                        .toList();
        if (!recentOutcomes.isEmpty()) {
            ctx.put("recentOutcomesForField", recentOutcomes);
        }

        return ctx;
    }

    public synchronized String recordBreakRun(
            BreakEvent event,
            int playbookVersion,
            String outcome,
            int llmCalls,
            int mcpCalls,
            long totalElapsedMs,
            List<TraceStep> trace,
            String proposalId) {
        String runId = "run:" + UUID.randomUUID().toString().substring(0, 8);
        g.addV(LABEL_BREAK_RUN)
                .property(T.id, runId)
                .property(VertexProperty.Cardinality.single, "breakType", event.breakType())
                .property(VertexProperty.Cardinality.single, "dataset", event.dataset())
                .property(VertexProperty.Cardinality.single, "field", event.field())
                .property(VertexProperty.Cardinality.single, "recordKey", event.recordKey())
                .property(VertexProperty.Cardinality.single, "outcome", outcome)
                .property(VertexProperty.Cardinality.single, "llmCalls", llmCalls)
                .property(VertexProperty.Cardinality.single, "mcpCalls", mcpCalls)
                .property(VertexProperty.Cardinality.single, "playbookVersion", playbookVersion)
                .property(VertexProperty.Cardinality.single, "totalElapsedMs", totalElapsedMs)
                .property(
                        VertexProperty.Cardinality.single,
                        "timestamp",
                        Instant.now().toString())
                .iterate();

        for (TraceStep step : trace) {
            if (g.V(step.stepId()).hasNext()) {
                g.V(runId)
                        .addE(EDGE_VISITED)
                        .to(__.V(step.stepId()))
                        .property("order", step.order())
                        .property("matchedExpr", step.matchedExpr())
                        .property("elapsedMs", step.elapsedMs())
                        .iterate();
            }
        }

        if (proposalId != null && !proposalId.isBlank() && g.V(proposalId).hasNext()) {
            g.V(runId).addE(EDGE_CREATED_PROPOSAL).to(__.V(proposalId)).iterate();
        }

        graphFactory.saveIfEmbedded();
        return runId;
    }

    public synchronized ProposalView createProposal(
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
            String fallbackTargetStepId) {

        String proposalId = "prop:" + UUID.randomUUID().toString().substring(0, 8);
        String createdAt = Instant.now().toString();
        int nextVersion = getPlaybookVersion() + 1;

        String slug = proposedToolName.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
        String proposedStepId = "step:mcp-" + slug + "-" + proposalId.substring(5, 9);

        addStep(
                proposedStepId,
                proposedStepName,
                "MCP_TOOL",
                proposedToolName,
                proposedArgsTemplate,
                proposedSaveAs,
                STATUS_PROPOSED,
                nextVersion,
                proposalId);

        if (g.V(fromStepId).hasNext()) {
            addNextEdge(fromStepId, proposedStepId, triggerExpr, 90, STATUS_PROPOSED, proposalId);
        }
        if (successTargetStepId != null && g.V(successTargetStepId).hasNext()) {
            addNextEdge(proposedStepId, successTargetStepId, successExpr, 10, STATUS_PROPOSED, proposalId);
        }
        if (fallbackTargetStepId != null
                && !fallbackTargetStepId.isBlank()
                && g.V(fallbackTargetStepId).hasNext()) {
            addNextEdge(
                    proposedStepId,
                    fallbackTargetStepId,
                    fallbackExpr == null || fallbackExpr.isBlank() ? "default" : fallbackExpr,
                    99,
                    STATUS_PROPOSED,
                    proposalId);
        }

        g.addV(LABEL_PROPOSAL)
                .property(T.id, proposalId)
                .property(VertexProperty.Cardinality.single, "status", "PENDING")
                .property(VertexProperty.Cardinality.single, "summary", summary)
                .property(VertexProperty.Cardinality.single, "rationale", rationale)
                .property(VertexProperty.Cardinality.single, "fromStepId", fromStepId)
                .property(VertexProperty.Cardinality.single, "triggerExpr", triggerExpr)
                .property(VertexProperty.Cardinality.single, "proposedStepId", proposedStepId)
                .property(VertexProperty.Cardinality.single, "proposedStepName", proposedStepName)
                .property(VertexProperty.Cardinality.single, "proposedStepKind", "MCP_TOOL")
                .property(VertexProperty.Cardinality.single, "proposedToolName", proposedToolName)
                .property(VertexProperty.Cardinality.single, "proposedSaveAs", proposedSaveAs)
                .property(VertexProperty.Cardinality.single, "proposedArgsTemplate", proposedArgsTemplate)
                .property(VertexProperty.Cardinality.single, "successExpr", successExpr)
                .property(VertexProperty.Cardinality.single, "successTargetStepId", successTargetStepId)
                .property(
                        VertexProperty.Cardinality.single,
                        "fallbackExpr",
                        fallbackExpr == null || fallbackExpr.isBlank() ? "default" : fallbackExpr)
                .property(
                        VertexProperty.Cardinality.single,
                        "fallbackTargetStepId",
                        fallbackTargetStepId == null ? "" : fallbackTargetStepId)
                .property(VertexProperty.Cardinality.single, "createdAt", createdAt)
                .iterate();

        graphFactory.saveIfEmbedded();
        return toProposalView(g.V(proposalId).next());
    }

    public synchronized ProposalView approveProposal(String proposalId) {
        Vertex propVertex = g.V(proposalId)
                .hasLabel(LABEL_PROPOSAL)
                .tryNext()
                .orElseThrow(() -> new IllegalArgumentException("Proposal not found: " + proposalId));

        if (!"PENDING".equals(stringProp(propVertex, "status"))) {
            return toProposalView(propVertex);
        }

        String fromStepId = stringProp(propVertex, "fromStepId");
        String triggerExpr = stringProp(propVertex, "triggerExpr");
        int newVersion = getPlaybookVersion() + 1;

        // Archive any existing ACTIVE edge on (fromStepId, triggerExpr) so the new deterministic MCP_TOOL step takes
        // over
        g.V(fromStepId)
                .outE(EDGE_NEXT)
                .has("status", STATUS_ACTIVE)
                .has("expr", triggerExpr)
                .property("status", STATUS_ARCHIVED)
                .iterate();

        g.V().hasLabel(LABEL_STEP)
                .has("proposalId", proposalId)
                .property(VertexProperty.Cardinality.single, "status", STATUS_ACTIVE)
                .property(VertexProperty.Cardinality.single, "version", newVersion)
                .iterate();

        g.E().hasLabel(EDGE_NEXT)
                .has("proposalId", proposalId)
                .property("status", STATUS_ACTIVE)
                .iterate();

        g.V(META_ID)
                .property(VertexProperty.Cardinality.single, "playbookVersion", newVersion)
                .iterate();

        g.V(proposalId)
                .property(VertexProperty.Cardinality.single, "status", "APPROVED")
                .iterate();

        graphFactory.saveIfEmbedded();
        return toProposalView(g.V(proposalId).next());
    }

    public synchronized ProposalView rejectProposal(String proposalId) {
        Vertex propVertex = g.V(proposalId)
                .hasLabel(LABEL_PROPOSAL)
                .tryNext()
                .orElseThrow(() -> new IllegalArgumentException("Proposal not found: " + proposalId));

        if (!"PENDING".equals(stringProp(propVertex, "status"))) {
            return toProposalView(propVertex);
        }

        g.E().hasLabel(EDGE_NEXT).has("proposalId", proposalId).drop().iterate();
        g.V().hasLabel(LABEL_STEP).has("proposalId", proposalId).drop().iterate();

        g.V(proposalId)
                .property(VertexProperty.Cardinality.single, "status", "REJECTED")
                .iterate();

        graphFactory.saveIfEmbedded();
        return toProposalView(g.V(proposalId).next());
    }

    public List<ProposalView> listProposals() {
        return g.V().hasLabel(LABEL_PROPOSAL).toList().stream()
                .map(this::toProposalView)
                .sorted(Comparator.comparing(ProposalView::createdAt).reversed())
                .toList();
    }

    public List<RunSummary> listRecentRuns() {
        return g.V().hasLabel(LABEL_BREAK_RUN).toList().stream()
                .map(v -> {
                    String runId = String.valueOf(v.id());
                    List<String> visited = g.V(runId).outE(EDGE_VISITED).toList().stream()
                            .sorted(Comparator.comparingInt(e -> intEdgeProp(e, "order", 0)))
                            .map(e -> String.valueOf(e.inVertex().id()))
                            .toList();
                    return new RunSummary(
                            runId,
                            intProp(v, "playbookVersion", 1),
                            stringProp(v, "breakType"),
                            stringProp(v, "dataset"),
                            stringProp(v, "field"),
                            stringProp(v, "outcome"),
                            intProp(v, "llmCalls", 0),
                            intProp(v, "mcpCalls", 0),
                            longProp(v, "totalElapsedMs", 0L),
                            stringProp(v, "timestamp"),
                            visited);
                })
                .sorted(Comparator.comparing(RunSummary::timestamp).reversed())
                .limit(20)
                .toList();
    }

    public TriageGraphSnapshot getSnapshot(boolean includeDomain) {
        List<Vertex> vertices = new ArrayList<>();
        vertices.addAll(g.V().hasLabel(LABEL_BREAK_TYPE).toList());
        vertices.addAll(g.V().hasLabel(LABEL_STEP)
                .has("status", P.within(STATUS_ACTIVE, STATUS_PROPOSED))
                .toList());
        if (includeDomain) {
            vertices.addAll(g.V().hasLabel(LABEL_DATASET).toList());
            vertices.addAll(g.V().hasLabel(LABEL_FIELD).toList());
        }

        Set<String> visibleIds = new HashSet<>();
        for (Vertex v : vertices) {
            visibleIds.add(String.valueOf(v.id()));
        }

        List<Edge> edges = g.E().toList().stream()
                .filter(e -> visibleIds.contains(String.valueOf(e.outVertex().id()))
                        && visibleIds.contains(String.valueOf(e.inVertex().id())))
                .filter(e -> !STATUS_ARCHIVED.equals(edgeProp(e, "status")))
                .toList();

        String gremlin = includeDomain
                ? "g.V().hasLabel('BreakType','Step','Dataset','Field').not(has('status','ARCHIVED'))"
                : "g.V().hasLabel('BreakType','Step').has('status', within('ACTIVE','PROPOSED'))";

        return new TriageGraphSnapshot(
                getPlaybookVersion(),
                vertices.stream().map(this::toGraphNode).toList(),
                edges.stream().map(this::toGraphEdge).toList(),
                gremlin);
    }

    public long countActiveSteps() {
        return g.V().hasLabel(LABEL_STEP).has("status", STATUS_ACTIVE).count().next();
    }

    public long countProposedSteps() {
        return g.V().hasLabel(LABEL_STEP).has("status", STATUS_PROPOSED).count().next();
    }

    public long countRuns() {
        return g.V().hasLabel(LABEL_BREAK_RUN).count().next();
    }

    public long countPendingProposals() {
        return g.V().hasLabel(LABEL_PROPOSAL).has("status", "PENDING").count().next();
    }

    private StepRecord toStepRecord(Vertex v) {
        return new StepRecord(
                String.valueOf(v.id()),
                stringProp(v, "name"),
                stringProp(v, "kind"),
                stringProp(v, "toolName"),
                stringProp(v, "argsTemplate"),
                stringProp(v, "saveAs"),
                stringProp(v, "status"),
                intProp(v, "version", 1));
    }

    private GraphNode toGraphNode(Vertex v) {
        String label = v.label();
        Map<String, Object> props = new LinkedHashMap<>();
        v.properties().forEachRemaining(p -> props.put(p.key(), p.value()));
        return new GraphNode(
                String.valueOf(v.id()),
                label,
                stringProp(v, "name"),
                LABEL_STEP.equals(label) ? stringProp(v, "kind") : label,
                stringProp(v, "toolName"),
                LABEL_STEP.equals(label) ? stringProp(v, "status") : STATUS_ACTIVE,
                intProp(v, "version", 1),
                props);
    }

    private GraphEdge toGraphEdge(Edge e) {
        String expr = edgeProp(e, "expr");
        String status = edgeProp(e, "status");
        return new GraphEdge(
                String.valueOf(e.id()),
                String.valueOf(e.outVertex().id()),
                String.valueOf(e.inVertex().id()),
                e.label(),
                expr.isBlank() ? e.label() : expr,
                intEdgeProp(e, "priority", 100),
                status.isBlank() ? STATUS_ACTIVE : status,
                edgeProp(e, "proposalId"));
    }

    private ProposalView toProposalView(Vertex v) {
        return new ProposalView(
                String.valueOf(v.id()),
                stringProp(v, "status"),
                stringProp(v, "summary"),
                stringProp(v, "rationale"),
                stringProp(v, "fromStepId"),
                stringProp(v, "triggerExpr"),
                stringProp(v, "proposedStepId"),
                stringProp(v, "proposedStepName"),
                stringProp(v, "proposedStepKind"),
                stringProp(v, "proposedToolName"),
                stringProp(v, "proposedSaveAs"),
                stringProp(v, "proposedArgsTemplate"),
                stringProp(v, "successExpr"),
                stringProp(v, "successTargetStepId"),
                stringProp(v, "fallbackExpr"),
                stringProp(v, "fallbackTargetStepId"),
                stringProp(v, "createdAt"));
    }

    private static String stringProp(Vertex v, String key) {
        VertexProperty<Object> prop = v.property(key);
        return prop.isPresent() && prop.value() != null ? prop.value().toString() : "";
    }

    private static int intProp(Vertex v, String key, int def) {
        VertexProperty<Object> prop = v.property(key);
        return prop.isPresent() && prop.value() instanceof Number n ? n.intValue() : def;
    }

    private static long longProp(Vertex v, String key, long def) {
        VertexProperty<Object> prop = v.property(key);
        return prop.isPresent() && prop.value() instanceof Number n ? n.longValue() : def;
    }

    private static String edgeProp(Edge e, String key) {
        var prop = e.property(key);
        return prop.isPresent() && prop.value() != null ? prop.value().toString() : "";
    }

    private static int intEdgeProp(Edge e, String key, int def) {
        var prop = e.property(key);
        return prop.isPresent() && prop.value() instanceof Number n ? n.intValue() : def;
    }

    public record StepRecord(
            String id,
            String name,
            String kind,
            String toolName,
            String argsTemplate,
            String saveAs,
            String status,
            int version) {}

    public record NextTransition(String expr, int priority, StepRecord target) {}
}
