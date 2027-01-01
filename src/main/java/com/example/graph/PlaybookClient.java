package com.example.graph;

import com.example.model.TriageModels.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Abstraction for reading the active Playbook Graph and recording proposals/audits.
 *
 * - In {@code control} (or single-JVM test mode): {@link LocalPlaybookClient} talks directly to TinkerGraph.
 * - In remote worker JVMs ({@code fast-worker}, {@code llm-worker}): {@link RemotePlaybookClient}
 *   calls the Control Plane's {@code /api/internal/playbook/*} endpoints over HTTP.
 */
public interface PlaybookClient {

    int getPlaybookVersion();

    Optional<PlaybookStep> findEntryStep(String breakType);

    Optional<PlaybookStep> findStepById(String stepId);

    List<PlaybookTransition> findActiveTransitions(String currentStepId);

    List<PlaybookStep> listActiveOutcomeSteps();

    Map<String, Object> getDomainContext(String dataset, String field);

    ProposalView createProposal(CreateProposalRequest request);

    void recordBreakRunAudit(RecordAuditRequest request);
}
