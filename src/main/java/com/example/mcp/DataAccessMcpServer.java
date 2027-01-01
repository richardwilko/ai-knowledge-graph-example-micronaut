package com.example.mcp;

import io.micronaut.json.JsonMapper;
import io.micronaut.mcp.annotations.Resource;
import io.micronaut.mcp.annotations.Tool;
import io.micronaut.mcp.annotations.ToolArg;
import jakarta.inject.Singleton;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Real Micronaut MCP Server exposing enterprise data-access tools over Streamable HTTP at {@code /mcp}.
 *
 * Every tool returns structured JSON so deterministic {@code MCP_TOOL} graph nodes can evaluate
 * Google CEL predicates (e.g. {@code feedCheck.healthy == false}) without fragile text parsing,
 * while {@code LLM} fallback nodes can dynamically discover the exact same tools via {@code tools/list}.
 */
@Singleton
public class DataAccessMcpServer {

    private final JsonMapper jsonMapper;

    public DataAccessMcpServer(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Tool(
            name = "check_newer_snapshot",
            description =
                    "Checks whether a null field has already been populated in a newer data snapshot (timing/late-arrival issue). Returns JSON: {nowPopulated: boolean, detail: string}.")
    public String checkNewerSnapshot(
            @ToolArg(description = "Dataset name, e.g. orders") String dataset,
            @ToolArg(description = "Field name, e.g. shipping_cost") String field,
            @ToolArg(description = "Record key, e.g. ORD-90210") String recordKey,
            @ToolArg(description = "Whether the field is still null in the latest snapshot")
                    boolean stillNullInLatestSnapshot)
            throws IOException {
        boolean nowPopulated = !stillNullInLatestSnapshot;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("nowPopulated", nowPopulated);
        result.put(
                "detail",
                nowPopulated
                        ? "Latest snapshot now has a non-null value for " + dataset + "." + field + " (" + recordKey
                                + ")."
                        : "Field " + dataset + "." + field + " is still null in the latest snapshot.");
        return jsonMapper.writeValueAsString(result);
    }

    @Tool(
            name = "lookup_reference_data",
            description =
                    "Checks whether required reference data exists and whether an internal corruption flag is set. Returns JSON: {refDataPresent: boolean, internalCorruptionFlag: boolean, detail: string}.")
    public String lookupReferenceData(
            @ToolArg(description = "Dataset name, e.g. orders") String dataset,
            @ToolArg(description = "Field name, e.g. sku") String field,
            @ToolArg(description = "Record key") String recordKey,
            @ToolArg(description = "Whether the reference lookup record is present") boolean refDataPresent,
            @ToolArg(description = "Whether internal corruption flag is set") boolean internalCorruptionFlag)
            throws IOException {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("refDataPresent", refDataPresent);
        result.put("internalCorruptionFlag", internalCorruptionFlag);
        String detail;
        if (!refDataPresent) {
            detail = "Required lookup record is missing in reference table for " + dataset + "." + field + ".";
        } else if (internalCorruptionFlag) {
            detail = "Reference data exists, but internal corruption flag is set on record " + recordKey + ".";
        } else {
            detail = "Reference data is present and no internal corruption flag was found.";
        }
        result.put("detail", detail);
        return jsonMapper.writeValueAsString(result);
    }

    @Tool(
            name = "get_upstream_feed_status",
            description =
                    "Checks health of the upstream partner/carrier data feed supplying a dataset. Returns JSON: {healthy: boolean, state: 'HEALTHY'|'DEGRADED', detail: string}.")
    public String getUpstreamFeedStatus(
            @ToolArg(description = "Dataset name, e.g. orders") String dataset,
            @ToolArg(description = "Simulated upstream feed health flag") boolean upstreamFeedHealthy)
            throws IOException {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("healthy", upstreamFeedHealthy);
        result.put("state", upstreamFeedHealthy ? "HEALTHY" : "DEGRADED");
        result.put(
                "detail",
                upstreamFeedHealthy
                        ? "Upstream partner feed for " + dataset + " reports HEALTHY."
                        : "Upstream partner feed for " + dataset + " is currently DEGRADED/delayed.");
        return jsonMapper.writeValueAsString(result);
    }

    @Tool(
            name = "check_maintenance_window",
            description =
                    "Checks the warehouse/platform maintenance schedule to see if missing values are expected during a planned maintenance window. Returns JSON: {inMaintenance: boolean, detail: string}.")
    public String checkMaintenanceWindow(
            @ToolArg(description = "Dataset name, e.g. orders") String dataset,
            @ToolArg(description = "Simulated maintenance window flag") boolean maintenanceWindow)
            throws IOException {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("inMaintenance", maintenanceWindow);
        result.put(
                "detail",
                maintenanceWindow
                        ? "Dataset " + dataset + " is inside a planned maintenance window; null value is expected."
                        : "Normal operating window — null value is not explained by planned maintenance.");
        return jsonMapper.writeValueAsString(result);
    }

    @Resource(
            uri = "triage://runbook/null-breaks",
            name = "null_breaks_runbook",
            title = "Null-Value Data Break Runbook",
            description =
                    "Operations runbook for diagnosing null-value data breaks, upstream partner feed outages, and planned maintenance windows.",
            mimeType = "text/markdown")
    public String nullBreaksRunbook() {
        return """
                # Null-Value Data Break Triage Runbook
                1. **Timing / Late Snapshot**: If `check_newer_snapshot` shows `nowPopulated == true`, rerun on the latest snapshot (`RERUN_ON_NEW_SNAPSHOT`).
                2. **Missing Reference Data**: If `lookup_reference_data` shows `refDataPresent == false`, escalate to Data Team (`NOTIFY_DATA_TEAM`).
                3. **Internal Corruption**: If `internalCorruptionFlag == true`, ack the break and carry on (`ACK_AND_CARRY_ON`).
                4. **Upstream Partner Feed Outage**: Call `get_upstream_feed_status`. If `healthy == false`, wait and retry (`WAIT_AND_RETRY_FEED`).
                5. **Planned Maintenance Window**: Call `check_maintenance_window`. If `inMaintenance == true`, ack expected maintenance gap (`ACK_EXPECTED_MAINTENANCE_GAP`).
                """;
    }

    @Resource(
            uri = "triage://schema/orders",
            name = "orders_schema",
            title = "Orders Dataset Schema & SLA",
            description = "Schema, ownership, and upstream dependencies for the orders dataset.",
            mimeType = "application/json")
    public String ordersSchema() {
        return """
                {
                  "dataset": "orders",
                  "ownerTeam": "Order Platform Team",
                  "slaCutoffUtc": "16:00",
                  "fields": {
                    "shipping_cost": { "nullable": false, "dependsOn": ["carrier_rates", "warehouse_schedule"] },
                    "sku": { "nullable": false, "dependsOn": ["product_catalog"] }
                  }
                }
                """;
    }
}
