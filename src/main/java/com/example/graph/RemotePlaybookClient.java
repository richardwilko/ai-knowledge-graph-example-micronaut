package com.example.graph;

import com.example.model.TriageModels.*;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.type.Argument;
import io.micronaut.json.JsonMapper;
import jakarta.inject.Singleton;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * HTTP {@link PlaybookClient} used by remote worker JVMs ({@code fast-worker}, {@code llm-worker})
 * to talk to the Control Plane's graph API over TCP.
 */
@Singleton
@Requires(property = "kg.role.control", value = "false")
public class RemotePlaybookClient implements PlaybookClient {

    private final String baseUrl;
    private final JsonMapper jsonMapper;
    private final HttpClient httpClient;

    public RemotePlaybookClient(
            @Value("${kg.control.url:`http://localhost:8080`}") String baseUrl, JsonMapper jsonMapper) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.jsonMapper = jsonMapper;
        this.httpClient =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Override
    public int getPlaybookVersion() {
        return get("/api/internal/playbook/version", Argument.of(Integer.class));
    }

    @Override
    public Optional<PlaybookStep> findEntryStep(String breakType) {
        return getOptional("/api/internal/playbook/entry/" + enc(breakType), PlaybookStep.class);
    }

    @Override
    public Optional<PlaybookStep> findStepById(String stepId) {
        return getOptional("/api/internal/playbook/step/" + enc(stepId), PlaybookStep.class);
    }

    @Override
    public List<PlaybookTransition> findActiveTransitions(String currentStepId) {
        return get(
                "/api/internal/playbook/step/" + enc(currentStepId) + "/transitions",
                Argument.listOf(PlaybookTransition.class));
    }

    @Override
    public List<PlaybookStep> listActiveOutcomeSteps() {
        return get("/api/internal/playbook/outcomes", Argument.listOf(PlaybookStep.class));
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> getDomainContext(String dataset, String field) {
        return get(
                "/api/internal/playbook/domain?dataset=" + enc(dataset) + "&field=" + enc(field),
                Argument.of(Map.class));
    }

    @Override
    public ProposalView createProposal(CreateProposalRequest request) {
        return post("/api/internal/playbook/proposals", request, ProposalView.class);
    }

    @Override
    public void recordBreakRunAudit(RecordAuditRequest request) {
        post("/api/internal/playbook/audit", request, Map.class);
    }

    private <T> T get(String path, Argument<T> type) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw new IllegalStateException("Control API GET " + path + " -> HTTP " + res.statusCode());
            }
            return jsonMapper.readValue(res.body(), type);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Control API GET " + path + " failed: " + e.getMessage(), e);
        }
    }

    private <T> Optional<T> getOptional(String path, Class<T> type) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 404) {
                return Optional.empty();
            }
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw new IllegalStateException("Control API GET " + path + " -> HTTP " + res.statusCode());
            }
            return Optional.ofNullable(jsonMapper.readValue(res.body(), type));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Control API GET " + path + " failed: " + e.getMessage(), e);
        }
    }

    private <T> T post(String path, Object body, Class<T> type) {
        try {
            String json = jsonMapper.writeValueAsString(body);
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw new IllegalStateException(
                        "Control API POST " + path + " -> HTTP " + res.statusCode() + ": " + res.body());
            }
            return jsonMapper.readValue(res.body(), type);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Control API POST " + path + " failed: " + e.getMessage(), e);
        }
    }

    private static String enc(String v) {
        return URLEncoder.encode(v == null ? "" : v, StandardCharsets.UTF_8);
    }
}
