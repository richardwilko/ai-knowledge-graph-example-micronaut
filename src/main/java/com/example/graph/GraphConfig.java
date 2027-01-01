package com.example.graph;

import io.micronaut.context.annotation.ConfigurationProperties;

@ConfigurationProperties("kg.graph")
public class GraphConfig {
    private String mode = "embedded";
    private String persistPath = "data/knowledge-graph.json";
    private String neptuneHost = "localhost";
    private int neptunePort = 8182;
    private boolean neptuneSsl = true;

    public String getMode() {
        return mode;
    }

    public void setMode(String mode) {
        this.mode = mode;
    }

    public String getPersistPath() {
        return persistPath;
    }

    public void setPersistPath(String persistPath) {
        this.persistPath = persistPath;
    }

    public String getNeptuneHost() {
        return neptuneHost;
    }

    public void setNeptuneHost(String neptuneHost) {
        this.neptuneHost = neptuneHost;
    }

    public int getNeptunePort() {
        return neptunePort;
    }

    public void setNeptunePort(int neptunePort) {
        this.neptunePort = neptunePort;
    }

    public boolean isNeptuneSsl() {
        return neptuneSsl;
    }

    public void setNeptuneSsl(boolean neptuneSsl) {
        this.neptuneSsl = neptuneSsl;
    }
}
