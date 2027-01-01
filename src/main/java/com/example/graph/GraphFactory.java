package com.example.graph;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Singleton;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.tinkerpop.gremlin.driver.Cluster;
import org.apache.tinkerpop.gremlin.driver.remote.DriverRemoteConnection;
import org.apache.tinkerpop.gremlin.process.traversal.AnonymousTraversalSource;
import org.apache.tinkerpop.gremlin.process.traversal.dsl.graph.GraphTraversalSource;
import org.apache.tinkerpop.gremlin.structure.io.IoCore;
import org.apache.tinkerpop.gremlin.tinkergraph.structure.TinkerGraph;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Provides a Neptune-compatible Apache TinkerPop {@link GraphTraversalSource}.
 *
 * <ul>
 *   <li><b>embedded</b> (default): runs an in-process {@link TinkerGraph} with optional GraphSON persistence.</li>
 *   <li><b>neptune</b>: connects to an AWS Neptune cluster over Gremlin WebSockets using {@link DriverRemoteConnection}.</li>
 * </ul>
 *
 * Every Gremlin traversal in {@link KnowledgeGraphRepository} uses standard TinkerPop 3.7 steps
 * without Java lambdas, so the same code runs unchanged against AWS Neptune.
 */
@Factory
@Requires(property = "kg.role.control", value = "true", defaultValue = "true")
public class GraphFactory {

    private static final Logger LOG = LoggerFactory.getLogger(GraphFactory.class);

    private final GraphConfig config;
    private TinkerGraph embeddedGraph;
    private Cluster neptuneCluster;
    private GraphTraversalSource traversalSource;

    public GraphFactory(GraphConfig config) {
        this.config = config;
    }

    @Singleton
    public GraphTraversalSource graphTraversalSource() {
        if ("neptune".equalsIgnoreCase(config.getMode())) {
            LOG.info(
                    "Connecting to AWS Neptune at {}:{}, ssl={}",
                    config.getNeptuneHost(),
                    config.getNeptunePort(),
                    config.isNeptuneSsl());
            this.neptuneCluster = Cluster.build()
                    .addContactPoint(config.getNeptuneHost())
                    .port(config.getNeptunePort())
                    .enableSsl(config.isNeptuneSsl())
                    .create();
            this.traversalSource =
                    AnonymousTraversalSource.traversal().withRemote(DriverRemoteConnection.using(neptuneCluster));
            return this.traversalSource;
        }

        LOG.info("Starting embedded Apache TinkerPop TinkerGraph (Neptune-compatible Gremlin 3.7)");
        this.embeddedGraph = TinkerGraph.open();
        this.traversalSource = embeddedGraph.traversal();
        loadIfPresent();
        return this.traversalSource;
    }

    public synchronized void saveIfEmbedded() {
        if (embeddedGraph == null
                || config.getPersistPath() == null
                || config.getPersistPath().isBlank()) {
            return;
        }
        try {
            Path path = Path.of(config.getPersistPath());
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            embeddedGraph.io(IoCore.graphson()).writeGraph(path.toString());
        } catch (Exception e) {
            LOG.warn("Failed to persist TinkerGraph snapshot to {}: {}", config.getPersistPath(), e.getMessage());
        }
    }

    private void loadIfPresent() {
        if (embeddedGraph == null
                || config.getPersistPath() == null
                || config.getPersistPath().isBlank()) {
            return;
        }
        Path path = Path.of(config.getPersistPath());
        if (Files.exists(path)) {
            try {
                embeddedGraph.io(IoCore.graphson()).readGraph(path.toString());
                LOG.info("Loaded persisted knowledge graph from {}", path.toAbsolutePath());
            } catch (Exception e) {
                LOG.warn("Could not load persisted graph from {}, starting fresh: {}", path, e.getMessage());
            }
        }
    }

    @PreDestroy
    public void close() {
        saveIfEmbedded();
        try {
            if (traversalSource != null) {
                traversalSource.close();
            }
        } catch (Exception ignored) {
        }
        if (neptuneCluster != null) {
            neptuneCluster.close();
        }
    }
}
