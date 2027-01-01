package com.example.infra;

import io.micronaut.configuration.jdbc.hikari.DatasourceConfiguration;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.h2.tools.Server;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts an embedded H2 TCP server on the control plane node before HikariCP creates the
 * {@code DataSource}, so separate worker JVMs ({@code fast-worker}, {@code llm-worker})
 * share the exact same durable {@code triage_runs} database (simulating AWS DynamoDB).
 */
@Context
@Requires(property = "kg.infra.h2-tcp", value = "true")
public class EmbeddedH2TcpServer implements BeanCreatedEventListener<DatasourceConfiguration> {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddedH2TcpServer.class);

    private final int port;
    private Server tcpServer;

    public EmbeddedH2TcpServer(@Value("${kg.infra.h2-tcp-port:9092}") int port) {
        this.port = port;
    }

    @Override
    public synchronized DatasourceConfiguration onCreated(BeanCreatedEvent<DatasourceConfiguration> event) {
        start();
        return event.getBean();
    }

    @PostConstruct
    public synchronized void start() {
        if (tcpServer != null) {
            return;
        }
        try {
            tcpServer = Server.createTcpServer("-tcp", "-tcpPort", String.valueOf(port), "-ifNotExists")
                    .start();
            LOG.info("Started embedded H2 TCP Server at tcp://localhost:{}", port);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to start H2 TCP Server on port " + port + ": " + e.getMessage(), e);
        }
    }

    @PreDestroy
    public synchronized void stop() {
        if (tcpServer != null) {
            tcpServer.stop();
            LOG.info("Stopped embedded H2 TCP Server");
            tcpServer = null;
        }
    }
}
