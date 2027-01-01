package com.example.api;

import com.example.graph.LocalPlaybookClient;
import com.example.model.TriageModels.*;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.*;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import java.util.List;
import java.util.Map;

/**
 * Internal Control Plane Playbook API consumed by remote worker JVMs ({@code fast-worker},
 * {@code llm-worker}) in distributed cluster mode.
 */
@Controller("/api/internal/playbook")
@ExecuteOn(TaskExecutors.BLOCKING)
@Requires(property = "kg.role.control", value = "true", defaultValue = "true")
public class InternalPlaybookController {

    private final LocalPlaybookClient playbook;

    public InternalPlaybookController(LocalPlaybookClient playbook) {
        this.playbook = playbook;
    }

    @Get("/version")
    public int version() {
        return playbook.getPlaybookVersion();
    }

    @Get("/entry/{breakType}")
    public HttpResponse<PlaybookStep> entry(@PathVariable String breakType) {
        return playbook.findEntryStep(breakType).map(HttpResponse::ok).orElseGet(HttpResponse::notFound);
    }

    @Get("/step/{stepId}")
    public HttpResponse<PlaybookStep> step(@PathVariable String stepId) {
        return playbook.findStepById(stepId).map(HttpResponse::ok).orElseGet(HttpResponse::notFound);
    }

    @Get("/step/{stepId}/transitions")
    public List<PlaybookTransition> transitions(@PathVariable String stepId) {
        return playbook.findActiveTransitions(stepId);
    }

    @Get("/outcomes")
    public List<PlaybookStep> outcomes() {
        return playbook.listActiveOutcomeSteps();
    }

    @Get("/domain")
    public Map<String, Object> domain(@QueryValue String dataset, @QueryValue String field) {
        return playbook.getDomainContext(dataset, field);
    }

    @Post("/proposals")
    public ProposalView createProposal(@Body CreateProposalRequest request) {
        return playbook.createProposal(request);
    }

    @Post("/audit")
    public Map<String, Object> recordAudit(@Body RecordAuditRequest request) {
        playbook.recordBreakRunAudit(request);
        return Map.of("recorded", true);
    }
}
