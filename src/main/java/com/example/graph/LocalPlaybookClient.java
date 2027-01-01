package com.example.graph;

import com.example.graph.TriageGraphRepository.NextTransition;
import com.example.graph.TriageGraphRepository.StepRecord;
import com.example.model.TriageModels.*;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Singleton
@Requires(property = "kg.role.control", value = "true", defaultValue = "true")
public class LocalPlaybookClient implements PlaybookClient {

    private final TriageGraphRepository repository;

    public LocalPlaybookClient(TriageGraphRepository repository) {
        this.repository = repository;
    }

    @Override
    public int getPlaybookVersion() {
        return repository.getPlaybookVersion();
    }

    @Override
    public Optional<PlaybookStep> findEntryStep(String breakType) {
        return repository.findEntryStep(breakType).map(LocalPlaybookClient::toDto);
    }

    @Override
    public Optional<PlaybookStep> findStepById(String stepId) {
        return repository.findStepById(stepId).map(LocalPlaybookClient::toDto);
    }

    @Override
    public List<PlaybookTransition> findActiveTransitions(String currentStepId) {
        return repository.findActiveTransitions(currentStepId).stream()
                .map(LocalPlaybookClient::toDto)
                .toList();
    }

    @Override
    public List<PlaybookStep> listActiveOutcomeSteps() {
        return repository.listActiveOutcomeSteps().stream()
                .map(LocalPlaybookClient::toDto)
                .toList();
    }

    @Override
    public Map<String, Object> getDomainContext(String dataset, String field) {
        return repository.getDomainContext(dataset, field);
    }

    @Override
    public ProposalView createProposal(CreateProposalRequest r) {
        return repository.createProposal(
                r.summary(),
                r.rationale(),
                r.fromStepId(),
                r.triggerExpr(),
                r.proposedStepName(),
                r.proposedToolName(),
                r.proposedSaveAs(),
                r.proposedArgsTemplate(),
                r.successExpr(),
                r.successTargetStepId(),
                r.fallbackExpr(),
                r.fallbackTargetStepId());
    }

    @Override
    public void recordBreakRunAudit(RecordAuditRequest r) {
        repository.recordBreakRun(
                r.event(),
                r.playbookVersion(),
                r.outcome(),
                r.llmCalls(),
                r.mcpCalls(),
                r.totalElapsedMs(),
                r.trace(),
                r.proposalId());
    }

    private static PlaybookStep toDto(StepRecord s) {
        return new PlaybookStep(
                s.id(), s.name(), s.kind(), s.toolName(), s.argsTemplate(), s.saveAs(), s.status(), s.version());
    }

    private static PlaybookTransition toDto(NextTransition t) {
        return new PlaybookTransition(t.expr(), t.priority(), toDto(t.target()));
    }
}
