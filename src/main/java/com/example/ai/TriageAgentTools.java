package com.example.ai;

import com.example.mcp.McpToolClient;
import com.example.service.ProgressTracker;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Read-only LangChain4j {@link Tool} bridge exposed to {@link TriageInvestigatorAiService}.
 *
 * Allows the LLM node to live-call MCP tools ({@code tools/call}) and read MCP resources
 * ({@code resources/read}) during novel-break investigations so it can verify root causes
 * before proposing a deterministic {@code MCP_TOOL} graph node + CEL edge.
 */
@Singleton
public class TriageAgentTools {

    private static final Logger LOG = LoggerFactory.getLogger(TriageAgentTools.class);

    private final McpToolClient mcpToolClient;
    private final JsonMapper jsonMapper;
    private final ProgressTracker progress;

    public TriageAgentTools(McpToolClient mcpToolClient, JsonMapper jsonMapper, ProgressTracker progress) {
        this.mcpToolClient = mcpToolClient;
        this.jsonMapper = jsonMapper;
        this.progress = progress;
    }

    @Tool(
            "Invoke a read-only MCP diagnostic tool by exact name with a JSON object of arguments to verify a hypothesis.")
    @SuppressWarnings("unchecked")
    public String callMcpTool(
            @P("Exact MCP tool name from AVAILABLE MCP TOOLS") String toolName,
            @P("JSON object string of arguments matching the tool's parameters") String argumentsJson) {
        progress.update("LLM_TOOL", "LLM invoked MCP tool '" + toolName + "' to verify root cause...", 0, 0);
        try {
            Map<String, Object> args = (argumentsJson == null || argumentsJson.isBlank())
                    ? Map.of()
                    : jsonMapper.readValue(argumentsJson, Map.class);
            Map<String, Object> result = mcpToolClient.callTool(toolName, args);
            String json = jsonMapper.writeValueAsString(result);
            LOG.info("[LLM->MCP] tools/call {}({}) -> {}", toolName, argumentsJson, json);
            return json;
        } catch (Exception e) {
            LOG.warn("[LLM->MCP] tools/call {} failed: {}", toolName, e.getMessage());
            return "{\"error\": \"" + e.getMessage() + "\"}";
        }
    }

    @Tool("Read an MCP resource (such as an operations runbook or dataset schema) by its exact URI.")
    public String readMcpResource(@P("Exact MCP resource URI from AVAILABLE MCP RESOURCES") String uri) {
        progress.update("LLM_TOOL", "LLM reading MCP resource '" + uri + "'...", 0, 0);
        try {
            String content = mcpToolClient.readResource(uri);
            LOG.info("[LLM->MCP] resources/read {} ({} chars)", uri, content.length());
            return content;
        } catch (Exception e) {
            LOG.warn("[LLM->MCP] resources/read {} failed: {}", uri, e.getMessage());
            return "Error reading resource: " + e.getMessage();
        }
    }
}
