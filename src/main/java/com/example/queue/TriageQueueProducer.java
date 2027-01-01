package com.example.queue;

import static io.micronaut.jms.activemq.artemis.configuration.ActiveMqArtemisConfiguration.CONNECTION_FACTORY_BEAN_NAME;

import io.micronaut.context.annotation.Requires;
import io.micronaut.jms.annotations.JMSProducer;
import io.micronaut.jms.annotations.Queue;
import io.micronaut.messaging.annotation.MessageBody;

/**
 * Micronaut JMS producer publishing tiny stateless {@code StepMessage} JSON payloads
 * to {@code triage-fast-queue} (deterministic MCP/OUTCOME steps) and {@code triage-llm-queue}
 * (bounded LLM investigation steps).
 */
@JMSProducer(CONNECTION_FACTORY_BEAN_NAME)
@Requires(property = "micronaut.jms.activemq.artemis.enabled", value = "true", defaultValue = "true")
public interface TriageQueueProducer {

    String FAST_QUEUE = "triage-fast-queue";
    String LLM_QUEUE = "triage-llm-queue";

    @Queue(FAST_QUEUE)
    void sendFast(@MessageBody String stepMessageJson);

    @Queue(LLM_QUEUE)
    void sendLlm(@MessageBody String stepMessageJson);
}
