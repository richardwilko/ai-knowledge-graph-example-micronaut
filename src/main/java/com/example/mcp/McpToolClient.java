package com.example.mcp;

import com.example.model.TriageModels.McpResourceDescriptor;
import com.example.model.TriageModels.McpToolDescriptor;
import io.micronaut.context.annotation.Value;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.tree.JsonNode;
import io.micronaut.runtime.server.EmbeddedServer;
import jakarta.inject.Singleton;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Lightweight MCP Streamable HTTP JSON-RPC 2.0 client used by deterministic {@code MCP_TOOL}
 * graph nodes to discover tools ({@code tools/list}) and invoke them ({@code tools/call}).
 *
 * Defaults to the local Micronaut MCP server at {@code /mcp}, or can target any external
 * enterprise MCP server via {@code kg.mcp.server-url}.
 */
@Singleton
public class McpToolClient {

    private final EmbeddedServer embeddedServer;
    private final JsonMapper jsonMapper;
    private final String configuredUrl;
    private final HttpClient httpClient;
    private final AtomicInteger requestId = new AtomicInteger(1);

    public McpToolClient(
            EmbeddedServer embeddedServer,
            JsonMapper jsonMapper,
            @Value("${kg.mcp.server-url:}") String configuredUrl) {
        this.embeddedServer = embeddedServer;
        this.jsonMapper = jsonMapper;
        this.configuredUrl = configuredUrl;
        this.httpClient =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    public String serverUrl() {
        if (configuredUrl != null && !configuredUrl.isBlank()) {
            return configuredUrl.trim();
        }
        return "http://localhost:" + embeddedServer.getPort() + "/mcp";
    }

    public List<McpToolDescriptor> listTools() {
        try {
            JsonNode result = rpc("tools/list", Map.of());
            JsonNode tools = result.get("tools");
            if (tools == null || !tools.isArray()) {
                return List.of();
            }
            List<McpToolDescriptor> list = new ArrayList<>();
            for (JsonNode t : tools.values()) {
                String name = textField(t, "name");
                String description = textField(t, "description");
                List<String> paramNames = new ArrayList<>();
                JsonNode schema = t.get("inputSchema");
                if (schema != null
                        && schema.get("properties") != null
                        && schema.get("properties").isObject()) {
                    for (Map.Entry<String, JsonNode> entry :
                            schema.get("properties").entries()) {
                        paramNames.add(entry.getKey());
                    }
                }
                list.add(new McpToolDescriptor(name, description, paramNames));
            }
            return list;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("MCP tools/list failed against " + serverUrl() + ": " + e.getMessage(), e);
        }
    }

    public List<McpResourceDescriptor> listResources() {
        try {
            JsonNode result = rpc("resources/list", Map.of());
            JsonNode resources = result.get("resources");
            if (resources == null || !resources.isArray()) {
                return List.of();
            }
            List<McpResourceDescriptor> list = new ArrayList<>();
            for (JsonNode r : resources.values()) {
                list.add(new McpResourceDescriptor(
                        textField(r, "uri"),
                        textField(r, "name"),
                        textField(r, "description"),
                        textField(r, "mimeType")));
            }
            return list;
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(
                    "MCP resources/list failed against " + serverUrl() + ": " + e.getMessage(), e);
        }
    }

    public String readResource(String uri) {
        try {
            JsonNode result = rpc("resources/read", Map.of("uri", uri));
            JsonNode contents = result.get("contents");
            if (contents != null && contents.isArray() && contents.size() > 0) {
                return textField(contents.get(0), "text");
            }
            return "";
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(
                    "MCP resources/read '" + uri + "' failed against " + serverUrl() + ": " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> callTool(String toolName, Map<String, Object> arguments) {
        try {
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("name", toolName);
            params.put("arguments", arguments == null ? Map.of() : arguments);

            JsonNode result = rpc("tools/call", params);
            JsonNode isError = result.get("isError");
            if (isError != null && isError.isBoolean() && isError.getBooleanValue()) {
                throw new IllegalStateException("MCP tool '" + toolName + "' returned error: " + result);
            }

            // MCP returns structured JSON inside content[0].text (or structuredContent)
            JsonNode structured = result.get("structuredContent");
            if (structured != null && structured.isObject()) {
                return jsonMapper.readValue(jsonMapper.writeValueAsString(structured), Map.class);
            }

            JsonNode content = result.get("content");
            if (content != null && content.isArray() && content.size() > 0) {
                JsonNode first = content.get(0);
                String text = textField(first, "text");
                if (!text.isBlank()) {
                    String trimmed = text.trim();
                    if (trimmed.startsWith("{")) {
                        return jsonMapper.readValue(trimmed, Map.class);
                    }
                    return Map.of("detail", trimmed);
                }
            }
            return Map.of();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(
                    "MCP tools/call '" + toolName + "' failed against " + serverUrl() + ": " + e.getMessage(), e);
        }
    }

    private JsonNode rpc(String method, Map<String, Object> params) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jsonrpc", "2.0");
        body.put("id", requestId.getAndIncrement());
        body.put("method", method);
        body.put("params", params);

        String jsonBody = jsonMapper.writeValueAsString(body);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(serverUrl()))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();

        HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() < 200 || res.statusCode() >= 300) {
            throw new IllegalStateException("MCP HTTP " + res.statusCode() + ": " + res.body());
        }

        String raw = extractJsonPayload(res.body());
        JsonNode root = jsonMapper.readValue(raw, JsonNode.class);
        JsonNode error = root.get("error");
        if (error != null && !error.isNull()) {
            throw new IllegalStateException("MCP JSON-RPC error: " + error);
        }
        JsonNode result = root.get("result");
        if (result == null) {
            throw new IllegalStateException("MCP JSON-RPC response missing 'result': " + raw);
        }
        return result;
    }

    private static String extractJsonPayload(String body) {
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.startsWith("{")) {
            return trimmed;
        }
        // Handle SSE framing (text/event-stream: "data: {...}")
        for (String line : trimmed.split("\\R")) {
            String l = line.trim();
            if (l.startsWith("data:")) {
                String data = l.substring(5).trim();
                if (data.startsWith("{")) {
                    return data;
                }
            }
        }
        return trimmed;
    }

    private static String textField(JsonNode node, String field) {
        JsonNode child = node.get(field);
        return child != null && child.isString() ? child.getStringValue() : "";
    }
}
