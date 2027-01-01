package com.example.infra;

import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.jms.activemq.artemis.configuration.properties.ActiveMqArtemisConfigurationProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.apache.activemq.artemis.core.config.Configuration;
import org.apache.activemq.artemis.core.config.impl.ConfigurationImpl;
import org.apache.activemq.artemis.core.server.embedded.EmbeddedActiveMQ;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts an embedded Apache ActiveMQ Artemis broker before Micronaut creates the JMS
 * ConnectionFactory, simulating AWS SQS ({@code triage-fast-queue} and {@code triage-llm-queue})
 * locally with zero Docker required.
 *
 * - Always binds {@code vm://0} for in-process connections (and tests).
 * - When {@code kg.infra.artemis-tcp=true} (control plane in cluster mode), also binds
 *   {@code tcp://0.0.0.0:61616} so external worker JVMs connect over real TCP.
 */
@Context
@Requires(property = "kg.infra.embedded-broker", value = "true", defaultValue = "true")
public class EmbeddedArtemisBroker implements BeanCreatedEventListener<ActiveMqArtemisConfigurationProperties> {

    private static final Logger LOG = LoggerFactory.getLogger(EmbeddedArtemisBroker.class);

    private final boolean tcpEnabled;
    private final int tcpPort;
    private EmbeddedActiveMQ broker;

    public EmbeddedArtemisBroker(
            @Value("${kg.infra.artemis-tcp:false}") boolean tcpEnabled,
            @Value("${kg.infra.artemis-tcp-port:61616}") int tcpPort) {
        this.tcpEnabled = tcpEnabled;
        this.tcpPort = tcpPort;
    }

    @Override
    public synchronized ActiveMqArtemisConfigurationProperties onCreated(
            BeanCreatedEvent<ActiveMqArtemisConfigurationProperties> event) {
        ensureStarted();
        return event.getBean();
    }

    @PostConstruct
    public synchronized void ensureStarted() {
        if (broker != null) {
            return;
        }
        try {
            Configuration config = new ConfigurationImpl();
            config.setPersistenceEnabled(false);
            config.setSecurityEnabled(false);
            config.setJMXManagementEnabled(false);
            config.addAcceptorConfiguration("in-vm", "vm://0");
            if (tcpEnabled) {
                config.addAcceptorConfiguration("tcp", "tcp://0.0.0.0:" + tcpPort);
            }

            broker = new EmbeddedActiveMQ();
            broker.setConfiguration(config);
            broker.start();
            LOG.info(
                    "Started embedded ActiveMQ Artemis broker (vm://0{})",
                    tcpEnabled ? " + tcp://localhost:" + tcpPort : "");
        } catch (Exception e) {
            throw new IllegalStateException("Failed to start embedded ActiveMQ Artemis broker: " + e.getMessage(), e);
        }
    }

    @PreDestroy
    public synchronized void stop() {
        if (broker != null) {
            try {
                broker.stop();
                LOG.info("Stopped embedded ActiveMQ Artemis broker");
            } catch (Exception ignored) {
            }
            broker = null;
        }
    }
}
