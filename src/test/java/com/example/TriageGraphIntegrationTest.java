package com.example;

import static org.junit.jupiter.api.Assertions.*;

import com.example.ai.GraphProposalAiService;
import com.example.ai.GraphProposalAiService.GraphUpdateProposal;
import com.example.ai.TriageAgentTools;
import com.example.ai.TriageInvestigatorAiService;
import com.example.ai.TriageInvestigatorAiService.LlmDiagnosis;
import com.example.model.TriageModels.*;
import com.example.service.SafeExpressionEvaluator;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

@MicronautTest
@Property(name = "kg.graph.persist-path", value = "")
class TriageGraphIntegrationTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Inject
    SafeExpressionEvaluator evaluator;

    @Inject
    TriageAgentTools agentTools;

    @Value("${langchain4j.ollama.base-url}")
    String ollamaBaseUrl;

    @Value("${langchain4j.ollama.model-name}")
    String ollamaModelName;

    @BeforeEach
    void resetPlaybook() {
        client.toBlocking().exchange(HttpRequest.POST("/api/graph/reset", ""));
    }

    @Test
    void celEvaluatorHandlesBooleanLogicAndRejectsInvalidSyntax() {
        var ctx = java.util.Map.<String, Object>of(
                "event", java.util.Map.of("dataset", "orders", "count", 3),
                "feedCheck", java.util.Map.of("healthy", false, "state", "DEGRADED"));

        assertTrue(evaluator.evaluate("feedCheck.healthy == false && event.dataset == 'orders'", ctx));
        assertTrue(evaluator.evaluate("event.count > 1 && feedCheck.state != 'HEALTHY'", ctx));
        assertFalse(evaluator.evaluate("feedCheck.healthy == true", ctx));
        assertTrue(evaluator.evaluate("default", ctx));

        assertTrue(evaluator.isValidExpression("feedCheck.healthy == false", List.of("feedCheck", "event")));
        assertFalse(evaluator.isValidExpression("feedCheck.healthy === ???", List.of("feedCheck", "event")));

        // Verify unquoted LLM placeholders in argsTemplate are sanitized cleanly
        var rendered = evaluator.renderArgs(
                "{\"upstreamFeedHealthy\": ${event.upstreamFeedHealthy}, \"dataset\": ${event.dataset}}",
                java.util.Map.of("event", java.util.Map.of("upstreamFeedHealthy", false, "dataset", "orders")));
        assertEquals(Boolean.FALSE, rendered.get("upstreamFeedHealthy"));
        assertEquals("orders", rendered.get("dataset"));
    }

    @Test
    void ollamaConfigAndMcpServerToolsDiscoveryWork() {
        assertEquals("http://localhost:11434", ollamaBaseUrl);
        assertEquals("qwen3.5:4b", ollamaModelName);

        List<McpToolDescriptor> tools = client.toBlocking()
                .retrieve(HttpRequest.GET("/api/mcp/tools"), Argument.listOf(McpToolDescriptor.class));
        List<String> names = tools.stream().map(McpToolDescriptor::name).toList();
        assertTrue(names.contains("check_newer_snapshot"));
        assertTrue(names.contains("lookup_reference_data"));
        assertTrue(names.contains("get_upstream_feed_status"));
        assertTrue(names.contains("check_maintenance_window"));

        List<McpResourceDescriptor> resources = client.toBlocking()
                .retrieve(HttpRequest.GET("/api/mcp/resources"), Argument.listOf(McpResourceDescriptor.class));
        List<String> uris = resources.stream().map(McpResourceDescriptor::uri).toList();
        assertTrue(uris.contains("triage://runbook/null-breaks"));
        assertTrue(uris.contains("triage://schema/orders"));

        String runbook = agentTools.readMcpResource("triage://runbook/null-breaks");
        assertTrue(runbook.contains("get_upstream_feed_status"));
        String feedJson = agentTools.callMcpTool(
                "get_upstream_feed_status", "{\"dataset\":\"orders\",\"upstreamFeedHealthy\":false}");
        assertTrue(feedJson.contains("DEGRADED"));
    }

    @Test
    void deterministicBreaksCallMcpToolsWithZeroLlmCalls() throws Exception {
        RunResult timing = runAndAwait(new BreakEvent(
                "NULL_VALUE", "orders", "shipping_cost", "ORD-1", false, true, false, true, false, "populated later"));
        assertEquals("COMPLETED", timing.status());
        assertEquals("RERUN_ON_NEW_SNAPSHOT", timing.outcome());
        assertEquals(0, timing.llmCalls());
        assertEquals(1, timing.mcpCalls());
        assertEquals(1, timing.playbookVersion());

        RunResult missingRef = runAndAwait(
                new BreakEvent("NULL_VALUE", "orders", "sku", "ORD-2", true, false, false, true, false, "missing sku"));
        assertEquals("COMPLETED", missingRef.status());
        assertEquals("NOTIFY_DATA_TEAM", missingRef.outcome());
        assertEquals(0, missingRef.llmCalls());
        assertEquals(2, missingRef.mcpCalls());
    }

    @Test
    void executionIsDecoupledFromProposalGenerationAndApprovalUpgradesPlaybook() throws Exception {
        BreakEvent feedOutage = new BreakEvent(
                "NULL_VALUE",
                "orders",
                "shipping_cost",
                "ORD-99",
                true,
                true,
                false,
                false,
                false,
                "Carrier rate feed outage");

        // 1. Live execution in v1 resolves via LLM with NO graph mutation / proposal created during execution
        RunResult v1Run = runAndAwait(feedOutage);
        assertEquals("COMPLETED", v1Run.status());
        assertEquals(1, v1Run.playbookVersion());
        assertEquals(2, v1Run.mcpCalls());
        assertEquals(1, v1Run.llmCalls());
        assertEquals("WAIT_AND_RETRY_FEED", v1Run.outcome());
        assertNull(v1Run.proposal(), "Live execution must NOT auto-create graph proposals");

        // 2. Separately trigger the Playbook Evolution agent on the completed run
        //    (TestGraphProposalAiService intentionally returns a wrong CEL field on attempt 1
        //     to prove the dry-run validation & self-correction retry loop!)
        ProposalView proposed = client.toBlocking()
                .retrieve(HttpRequest.POST("/api/proposals/generate/" + v1Run.runId(), ""), ProposalView.class);
        assertEquals("PENDING", proposed.status());
        assertEquals("get_upstream_feed_status", proposed.proposedToolName());
        assertTrue(proposed.rationale().contains("Verified ✓ on attempt 2/3"), "Expected self-correction on attempt 2");

        // 3. Human approves the proposal -> promotes MCP_TOOL step & CEL edges to ACTIVE (v2)
        ProposalView approved = client.toBlocking()
                .retrieve(HttpRequest.POST("/api/proposals/" + proposed.id() + "/approve", ""), ProposalView.class);
        assertEquals("APPROVED", approved.status());

        StatusView statusAfter = client.toBlocking().retrieve(HttpRequest.GET("/api/status"), StatusView.class);
        assertEquals(2, statusAfter.playbookVersion());
        assertEquals(0, statusAfter.proposedSteps());

        // 4. Re-running the exact same break in v2 now executes deterministically with 0 LLM calls!
        RunResult v2Run = runAndAwait(feedOutage);
        assertEquals("COMPLETED", v2Run.status());
        assertEquals(2, v2Run.playbookVersion());
        assertEquals(3, v2Run.mcpCalls());
        assertEquals(0, v2Run.llmCalls());
        assertEquals("WAIT_AND_RETRY_FEED", v2Run.outcome());
    }

    private RunResult runAndAwait(BreakEvent event) throws InterruptedException {
        RunResult started = client.toBlocking().retrieve(HttpRequest.POST("/api/triage/run", event), RunResult.class);
        long deadline = System.currentTimeMillis() + 10_000L;
        RunResult current = started;
        while ("RUNNING".equals(current.status()) && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
            current = client.toBlocking()
                    .retrieve(HttpRequest.GET("/api/triage/runs/" + started.runId()), RunResult.class);
        }
        return current;
    }

    @Singleton
    @Replaces(TriageInvestigatorAiService.class)
    static class TestTriageInvestigatorAiService implements TriageInvestigatorAiService {
        @Override
        public LlmDiagnosis diagnose(
                String contextJson,
                String traceJson,
                String mcpToolsJson,
                String mcpResourcesJson,
                String outcomesJson) {
            return new LlmDiagnosis(
                    "WAIT_AND_RETRY_FEED", "Upstream carrier rate feed is degraded, causing null shipping_cost.");
        }
    }

    @Singleton
    @Replaces(GraphProposalAiService.class)
    static class TestGraphProposalAiService implements GraphProposalAiService {
        @Override
        public GraphUpdateProposal proposeUpdate(
                String lastStepId,
                String triggerExpr,
                String outcome,
                String analysis,
                String contextJson,
                String traceJson,
                String mcpToolsJson,
                String mcpResourcesJson,
                String outcomesJson,
                String validationFeedback) {
            // Attempt 1 intentionally uses a wrong field name ('isHealthy') to test dry-run validation + retry!
            if (validationFeedback == null || validationFeedback.isBlank()) {
                return new GraphUpdateProposal(
                        true,
                        "Add MCP_TOOL step get_upstream_feed_status after Lookup Reference Data",
                        "Deterministically checks upstream feed health via MCP with 0 LLM calls.",
                        "Check Upstream Feed",
                        "get_upstream_feed_status",
                        "feedCheck",
                        "{\"dataset\":\"${event.dataset}\",\"upstreamFeedHealthy\":\"${event.upstreamFeedHealthy}\"}",
                        "feedCheck.isHealthy == false",
                        "step:outcome-wait-retry-feed",
                        "default");
            }
            // Attempt 2 self-corrects using the dry-run feedback ('healthy')
            return new GraphUpdateProposal(
                    true,
                    "Add MCP_TOOL step get_upstream_feed_status after Lookup Reference Data",
                    "Deterministically checks upstream feed health via MCP with 0 LLM calls.",
                    "Check Upstream Feed",
                    "get_upstream_feed_status",
                    "feedCheck",
                    "{\"dataset\":\"${event.dataset}\",\"upstreamFeedHealthy\":\"${event.upstreamFeedHealthy}\"}",
                    "feedCheck.healthy == false",
                    "step:outcome-wait-retry-feed",
                    "default");
        }
    }
}
