package com.example;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Local distributed cluster launcher invoked by {@code ./gradlew run}.
 *
 * Spins up 3 independent Micronaut JVMs on separate ports, communicating over real TCP:
 * 1. {@code control}    (:8080) — Control Plane UI/API, Control Panel, TinkerGraph, Artemis (:61616), H2 TCP (:9092)
 * 2. {@code mcp}        (:8081) — Standalone Micronaut MCP Server (/mcp)
 * 3. {@code worker}     (:8082) — Stateless JMS worker on {@code triage-fast-queue} & {@code triage-llm-queue}
 */
public class ClusterLauncher {

    private static final String RESET = "\u001B[0m";
    private static final String CYAN = "\u001B[36m";
    private static final String GREEN = "\u001B[32m";
    private static final String YELLOW = "\u001B[33m";
    private static final String PURPLE = "\u001B[35m";

    public static void main(String[] args) throws Exception {
        String javaBin = PathOfJava();
        String classpath = System.getProperty("java.class.path");

        List<Process> children = new ArrayList<>();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println("\nShutting down all 3 triage cluster components...");
            for (int i = children.size() - 1; i >= 0; i--) {
                Process p = children.get(i);
                if (p.isAlive()) {
                    p.destroy();
                }
            }
            for (Process p : children) {
                try {
                    p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS);
                    if (p.isAlive()) {
                        p.destroyForcibly();
                    }
                } catch (InterruptedException ignored) {
                }
            }
        }));

        System.out.println("=== Launching Local Distributed Triage Cluster (3 JVMs) ===");

        // 1. Start Control Plane first (hosts Artemis :61616, H2 :9092, Control API :8080, Control Panel)
        Process control = spawn(javaBin, classpath, "dev,control", CYAN, "control");
        children.add(control);
        waitForHttpReady("http://localhost:8080/api/status", Duration.ofSeconds(30));
        waitForTcpReady("localhost", 61616, Duration.ofSeconds(15));
        waitForTcpReady("localhost", 9092, Duration.ofSeconds(15));

        // 2. Start MCP Server + Worker in parallel
        children.add(spawn(javaBin, classpath, "mcp", GREEN, "mcp-server"));
        children.add(spawn(javaBin, classpath, "worker", YELLOW, "worker"));

        System.out.println("=== Cluster Ready! Open http://localhost:8080 (Ctrl+C to stop all 3 JVMs) ===");

        // Keep launcher alive until control plane exits or Ctrl+C
        int exitCode = control.waitFor();
        System.exit(exitCode);
    }

    private static Process spawn(String javaBin, String classpath, String env, String color, String label)
            throws IOException {
        ProcessBuilder pb = new ProcessBuilder(
                javaBin, "-Dmicronaut.environments=" + env, "-cp", classpath, Application.class.getName());
        pb.redirectErrorStream(true);
        Process process = pb.start();

        Thread logPump = new Thread(
                () -> {
                    try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            System.out.printf("%s[%-11s]%s %s%n", color, label, RESET, line);
                        }
                    } catch (IOException ignored) {
                    }
                },
                "logs-" + label);
        logPump.setDaemon(true);
        logPump.start();
        return process;
    }

    private static void waitForHttpReady(String url, Duration timeout) throws InterruptedException {
        HttpClient client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(Duration.ofSeconds(1))
                        .GET()
                        .build();
                HttpResponse<String> res = client.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 200 && res.statusCode() < 300) {
                    return;
                }
            } catch (Exception ignored) {
            }
            Thread.sleep(300);
        }
        throw new IllegalStateException("Timed out waiting for Control Plane at " + url);
    }

    private static void waitForTcpReady(String host, int port, Duration timeout) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            try (var socket = new java.net.Socket(host, port)) {
                return;
            } catch (IOException ignored) {
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("Timed out waiting for TCP port " + host + ":" + port);
    }

    private static String PathOfJava() {
        return java.nio.file.Path.of(System.getProperty("java.home"), "bin", "java")
                .toString();
    }
}
