package com.example.queue;

import static io.micronaut.jms.activemq.artemis.configuration.ActiveMqArtemisConfiguration.CONNECTION_FACTORY_BEAN_NAME;

import com.example.model.TriageModels.StepMessage;
import com.example.service.TriageEngine;
import io.micronaut.context.annotation.Requires;
import io.micronaut.jms.annotations.JMSListener;
import io.micronaut.jms.annotations.Queue;
import io.micronaut.json.JsonMapper;
import io.micronaut.messaging.annotation.MessageBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Stateless JMS worker consuming both {@code triage-fast-queue} (deterministic MCP/OUTCOME steps)
 * and {@code triage-llm-queue} (bounded LLM investigation steps).
 * Runs in its own JVM in cluster mode ({@code worker}).
 */
@JMSListener(CONNECTION_FACTORY_BEAN_NAME)
@Requires(property = "kg.role.worker", value = "true", defaultValue = "true")
public class TriageStepWorker {

    private static final Logger LOG = LoggerFactory.getLogger(TriageStepWorker.class);

    private final TriageEngine engine;
    private final JsonMapper jsonMapper;

    public TriageStepWorker(TriageEngine engine, JsonMapper jsonMapper) {
        this.engine = engine;
        this.jsonMapper = jsonMapper;
    }

    @Queue(TriageQueueProducer.FAST_QUEUE)
    public void onFastStep(@MessageBody String payload) {
        try {
            StepMessage msg = jsonMapper.readValue(payload, StepMessage.class);
            engine.executeFastStep(msg);
        } catch (Exception e) {
            LOG.error("[worker] Failed processing fast step {}: {}", payload, e.getMessage(), e);
        }
    }

    @Queue(TriageQueueProducer.LLM_QUEUE)
    public void onLlmStep(@MessageBody String payload) {
        try {
            StepMessage msg = jsonMapper.readValue(payload, StepMessage.class);
            engine.executeLlmStep(msg);
        } catch (Exception e) {
            LOG.error("[worker] Failed processing LLM step {}: {}", payload, e.getMessage(), e);
        }
    }
}
