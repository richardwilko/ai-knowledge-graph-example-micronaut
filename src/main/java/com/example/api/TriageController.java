package com.example.api;

import com.example.graph.GraphConfig;
import com.example.graph.TriageGraphRepository;
import com.example.graph.TriagePlaybookSeeder;
import com.example.mcp.McpToolClient;
import com.example.model.TriageModels.*;
import com.example.service.GraphProposalService;
import com.example.service.ProgressTracker;
import com.example.service.ProgressTracker.ProgressState;
import com.example.service.TriageEngine;
import com.example.state.RunStateStore;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.*;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import java.util.List;

@Controller("/api")
@ExecuteOn(TaskExecutors.BLOCKING)
@Requires(property = "kg.role.control", value = "true", defaultValue = "true")
public class TriageController {

    private final TriageGraphRepository repository;
    private final TriagePlaybookSeeder seeder;
    private final TriageEngine engine;
    private final GraphProposalService proposalService;
    private final RunStateStore stateStore;
    private final McpToolClient mcpToolClient;
    private final GraphConfig graphConfig;
    private final ProgressTracker progressTracker;
    private final String llmModelName;

    public TriageController(
            TriageGraphRepository repository,
            TriagePlaybookSeeder seeder,
            TriageEngine engine,
            GraphProposalService proposalService,
            RunStateStore stateStore,
            McpToolClient mcpToolClient,
            GraphConfig graphConfig,
            ProgressTracker progressTracker,
            @Value("${langchain4j.ollama.model-name:`qwen3.5:4b`}") String llmModelName) {
        this.repository = repository;
        this.seeder = seeder;
        this.engine = engine;
        this.proposalService = proposalService;
        this.stateStore = stateStore;
        this.mcpToolClient = mcpToolClient;
        this.graphConfig = graphConfig;
        this.progressTracker = progressTracker;
        this.llmModelName = llmModelName;
    }

    @Get("/status")
    public StatusView status() {
        String engineName = "neptune".equalsIgnoreCase(graphConfig.getMode())
                ? "AWS Neptune (" + graphConfig.getNeptuneHost() + ":" + graphConfig.getNeptunePort() + ")"
                : "TinkerGraph 3.7 · Artemis JMS · H2 RunState";

        return new StatusView(
                graphConfig.getMode(),
                engineName,
                mcpToolClient.serverUrl(),
                "LangChain4j (" + llmModelName + ")",
                true,
                "Distributed Option A: Control + MCP Server + Stateless JMS Worker.",
                repository.getPlaybookVersion(),
                repository.countActiveSteps(),
                repository.countProposedSteps(),
                stateStore.countRuns(),
                repository.countPendingProposals());
    }

    @Get("/progress")
    public ProgressState progress() {
        return progressTracker.current();
    }

    @Get("/graph")
    public TriageGraphSnapshot getGraph(@QueryValue(defaultValue = "false") boolean includeDomain) {
        return repository.getSnapshot(includeDomain);
    }

    @Get("/mcp/tools")
    public List<McpToolDescriptor> listMcpTools() {
        return mcpToolClient.listTools();
    }

    @Get("/mcp/resources")
    public List<McpResourceDescriptor> listMcpResources() {
        return mcpToolClient.listResources();
    }

    @Post("/triage/run")
    public RunResult runTriage(@Body BreakEvent event) {
        return engine.startRun(event);
    }

    @Get("/triage/runs/{runId}")
    public HttpResponse<RunResult> getRun(@PathVariable String runId) {
        return engine.getRun(runId).map(HttpResponse::ok).orElseGet(HttpResponse::notFound);
    }

    @Get("/runs")
    public List<RunSummary> listRuns() {
        return stateStore.listRecent(20);
    }

    @Get("/proposals")
    public List<ProposalView> listProposals() {
        return repository.listProposals();
    }

    @Post("/proposals/generate/{runId}")
    public ProposalView generateProposal(@PathVariable String runId) {
        return proposalService.generateProposalForRun(runId);
    }

    @Post("/proposals/{id}/approve")
    public ProposalView approveProposal(@PathVariable String id) {
        return repository.approveProposal(id);
    }

    @Post("/proposals/{id}/reject")
    public ProposalView rejectProposal(@PathVariable String id) {
        return repository.rejectProposal(id);
    }

    @Post("/graph/reset")
    public TriageGraphSnapshot resetGraph() {
        seeder.resetToSeed();
        stateStore.clearAll();
        return repository.getSnapshot(false);
    }
}
