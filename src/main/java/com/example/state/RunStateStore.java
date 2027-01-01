package com.example.state;

import com.example.model.TriageModels.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Durable run-state store simulating AWS DynamoDB (backed locally by embedded H2).
 *
 * Stateless worker JVMs load and update a run's execution context and step trace here
 * between JMS queue hops so no execution state lives in JVM memory.
 */
public interface RunStateStore {

    RunState createRun(String runId, int playbookVersion, BreakEvent event, Map<String, Object> initialContext);

    Optional<RunState> findById(String runId);

    void save(RunState state);

    List<RunSummary> listRecent(int limit);

    long countRuns();

    void clearAll();

    record RunState(
            String runId,
            int playbookVersion,
            String status,
            BreakEvent event,
            Map<String, Object> context,
            List<TraceStep> trace,
            String outcome,
            String summary,
            int llmCalls,
            int mcpCalls,
            ProposalView proposal,
            String lastToolStepId,
            String lastMatchedExpr,
            long startedAtEpochMs,
            long totalElapsedMs,
            String createdAt) {}
}
