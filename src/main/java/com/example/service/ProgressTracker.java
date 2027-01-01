package com.example.service;

import io.micronaut.serde.annotation.Serdeable;
import jakarta.inject.Singleton;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Tracks the currently running ingestion or GraphRAG step and logs progress to the console
 * so both terminal logs and the web UI can display live progress during local LLM calls.
 */
@Singleton
public class ProgressTracker {

    private static final Logger LOG = LoggerFactory.getLogger(ProgressTracker.class);

    private final AtomicReference<ProgressState> state = new AtomicReference<>(ProgressState.idle());

    public void update(String phase, String message, int completed, int total) {
        LOG.info("[{}] {}{}", phase, message, total > 0 ? " (" + completed + "/" + total + ")" : "");
        state.set(new ProgressState(true, phase, message, completed, total));
    }

    public void clear(String completionMessage) {
        if (completionMessage != null && !completionMessage.isBlank()) {
            LOG.info("[DONE] {}", completionMessage);
        }
        state.set(ProgressState.idle());
    }

    public ProgressState current() {
        return state.get();
    }

    @Serdeable
    public record ProgressState(boolean active, String phase, String message, int completed, int total) {
        public static ProgressState idle() {
            return new ProgressState(false, "idle", "", 0, 0);
        }
    }
}
