package com.example.state;

import com.example.infra.EmbeddedH2TcpServer;
import com.example.model.TriageModels.*;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import jakarta.annotation.PostConstruct;
import jakarta.inject.Singleton;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import javax.sql.DataSource;

/**
 * Micronaut SQL (HikariCP {@link DataSource}) + H2 implementation of {@link RunStateStore},
 * simulating AWS DynamoDB for durable run state across stateless worker JVMs.
 */
@Singleton
@Requires(property = "kg.state.enabled", value = "true", defaultValue = "true")
public class H2RunStateStore implements RunStateStore {

    private final DataSource dataSource;
    private final JsonMapper jsonMapper;

    public H2RunStateStore(DataSource dataSource, JsonMapper jsonMapper, Optional<EmbeddedH2TcpServer> h2TcpServer) {
        this.dataSource = dataSource;
        this.jsonMapper = jsonMapper;
    }

    @PostConstruct
    public void initSchema() {
        String ddl = """
                CREATE TABLE IF NOT EXISTS triage_runs (
                    run_id VARCHAR(64) PRIMARY KEY,
                    playbook_version INT NOT NULL,
                    status VARCHAR(32) NOT NULL,
                    event_json CLOB NOT NULL,
                    context_json CLOB NOT NULL,
                    trace_json CLOB NOT NULL,
                    outcome VARCHAR(128),
                    summary CLOB,
                    llm_calls INT NOT NULL,
                    mcp_calls INT NOT NULL,
                    proposal_json CLOB,
                    last_tool_step_id VARCHAR(128),
                    last_matched_expr VARCHAR(512),
                    started_at_ms BIGINT NOT NULL,
                    total_elapsed_ms BIGINT NOT NULL,
                    created_at VARCHAR(64) NOT NULL
                )
                """;
        try (Connection conn = dataSource.getConnection();
                Statement st = conn.createStatement()) {
            st.execute(ddl);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to initialize H2 triage_runs table: " + e.getMessage(), e);
        }
    }

    @Override
    public RunState createRun(String runId, int playbookVersion, BreakEvent event, Map<String, Object> initialContext) {
        RunState state = new RunState(
                runId,
                playbookVersion,
                "RUNNING",
                event,
                initialContext,
                new ArrayList<>(),
                "RUNNING",
                "Queued for distributed triage execution...",
                0,
                0,
                null,
                null,
                "default",
                System.currentTimeMillis(),
                0L,
                Instant.now().toString());
        save(state);
        return state;
    }

    @Override
    public Optional<RunState> findById(String runId) {
        String sql = "SELECT * FROM triage_runs WHERE run_id = ?";
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Optional.of(mapRow(rs));
                }
            }
            return Optional.empty();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to load RunState " + runId + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void save(RunState s) {
        String sql = """
                MERGE INTO triage_runs (
                    run_id, playbook_version, status, event_json, context_json, trace_json,
                    outcome, summary, llm_calls, mcp_calls, proposal_json, last_tool_step_id,
                    last_matched_expr, started_at_ms, total_elapsed_ms, created_at
                ) KEY (run_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, s.runId());
            ps.setInt(2, s.playbookVersion());
            ps.setString(3, s.status());
            ps.setString(4, jsonMapper.writeValueAsString(s.event()));
            ps.setString(5, jsonMapper.writeValueAsString(s.context()));
            ps.setString(6, jsonMapper.writeValueAsString(s.trace()));
            ps.setString(7, s.outcome());
            ps.setString(8, s.summary());
            ps.setInt(9, s.llmCalls());
            ps.setInt(10, s.mcpCalls());
            ps.setString(11, s.proposal() == null ? null : jsonMapper.writeValueAsString(s.proposal()));
            ps.setString(12, s.lastToolStepId());
            ps.setString(13, s.lastMatchedExpr());
            ps.setLong(14, s.startedAtEpochMs());
            ps.setLong(15, s.totalElapsedMs());
            ps.setString(16, s.createdAt());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to save RunState " + s.runId() + ": " + e.getMessage(), e);
        }
    }

    @Override
    public List<RunSummary> listRecent(int limit) {
        String sql = "SELECT * FROM triage_runs ORDER BY started_at_ms DESC LIMIT ?";
        List<RunSummary> out = new ArrayList<>();
        try (Connection conn = dataSource.getConnection();
                PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    RunState s = mapRow(rs);
                    out.add(new RunSummary(
                            s.runId(),
                            s.playbookVersion(),
                            s.event().breakType(),
                            s.event().dataset(),
                            s.event().field(),
                            s.outcome(),
                            s.llmCalls(),
                            s.mcpCalls(),
                            s.totalElapsedMs(),
                            s.createdAt(),
                            s.trace().stream().map(TraceStep::stepId).toList()));
                }
            }
            return out;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to list recent runs: " + e.getMessage(), e);
        }
    }

    @Override
    public long countRuns() {
        try (Connection conn = dataSource.getConnection();
                Statement st = conn.createStatement();
                ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM triage_runs")) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (SQLException e) {
            return 0L;
        }
    }

    @Override
    public void clearAll() {
        try (Connection conn = dataSource.getConnection();
                Statement st = conn.createStatement()) {
            st.executeUpdate("DELETE FROM triage_runs");
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to clear H2 triage_runs: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private RunState mapRow(ResultSet rs) throws Exception {
        BreakEvent event = jsonMapper.readValue(rs.getString("event_json"), BreakEvent.class);
        Map<String, Object> context = jsonMapper.readValue(rs.getString("context_json"), Map.class);
        List<TraceStep> trace = jsonMapper.readValue(rs.getString("trace_json"), Argument.listOf(TraceStep.class));
        String propJson = rs.getString("proposal_json");
        ProposalView proposal =
                (propJson == null || propJson.isBlank()) ? null : jsonMapper.readValue(propJson, ProposalView.class);

        return new RunState(
                rs.getString("run_id"),
                rs.getInt("playbook_version"),
                rs.getString("status"),
                event,
                new LinkedHashMap<>(context),
                new ArrayList<>(trace),
                rs.getString("outcome"),
                rs.getString("summary"),
                rs.getInt("llm_calls"),
                rs.getInt("mcp_calls"),
                proposal,
                rs.getString("last_tool_step_id"),
                rs.getString("last_matched_expr"),
                rs.getLong("started_at_ms"),
                rs.getLong("total_elapsed_ms"),
                rs.getString("created_at"));
    }
}
