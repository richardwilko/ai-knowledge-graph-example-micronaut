package com.example.graph;

import static com.example.graph.TriageGraphRepository.STATUS_ACTIVE;
import static com.example.graph.TriageGraphRepository.STEP_LLM_INVESTIGATE;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.StartupEvent;
import jakarta.inject.Singleton;

/**
 * Seeds the initial v1 data-driven Data Break Triage Playbook using:
 * - Generic {@code MCP_TOOL} vertices calling the Micronaut MCP server ({@code /mcp})
 * - Google CEL predicates on {@code NEXT} edges (evaluated in priority order)
 * - A domain Knowledge Graph ({@code Dataset}, {@code Field}, {@code DEPENDS_ON}) for LLM context
 *
 * Notice that {@code get_upstream_feed_status} and {@code check_maintenance_window} are exposed
 * by the MCP server, but intentionally NOT wired into v1 — letting the LLM Investigator
 * discover them via MCP {@code tools/list} and propose wiring them into v2+.
 */
@Singleton
@Requires(property = "kg.role.control", value = "true", defaultValue = "true")
public class TriagePlaybookSeeder implements ApplicationEventListener<StartupEvent> {

    private final TriageGraphRepository repository;

    public TriagePlaybookSeeder(TriageGraphRepository repository) {
        this.repository = repository;
    }

    @Override
    public void onApplicationEvent(StartupEvent event) {
        seedIfEmpty();
    }

    public synchronized void seedIfEmpty() {
        if (!repository.isInitialized()) {
            seedInitialPlaybook();
        }
    }

    public synchronized void resetToSeed() {
        repository.clearAll();
        seedInitialPlaybook();
    }

    public synchronized void seedInitialPlaybook() {
        repository.initPlaybookMeta(1);

        // Break Type entry point
        repository.addBreakType(
                "break:NULL_VALUE", "NULL_VALUE", "Required field is unexpectedly null in a downstream dataset");

        // v1 Active Playbook Steps (generic MCP_TOOL nodes configured purely via vertex properties)
        repository.addStep(
                "step:check-snapshot",
                "Check Newer Snapshot",
                "MCP_TOOL",
                "check_newer_snapshot",
                "{\"dataset\":\"${event.dataset}\",\"field\":\"${event.field}\",\"recordKey\":\"${event.recordKey}\",\"stillNullInLatestSnapshot\":\"${event.stillNullInLatestSnapshot}\"}",
                "snapshotCheck",
                STATUS_ACTIVE,
                1,
                "");

        repository.addStep(
                "step:check-ref-data",
                "Lookup Reference Data",
                "MCP_TOOL",
                "lookup_reference_data",
                "{\"dataset\":\"${event.dataset}\",\"field\":\"${event.field}\",\"recordKey\":\"${event.recordKey}\",\"refDataPresent\":\"${event.refDataPresent}\",\"internalCorruptionFlag\":\"${event.internalCorruptionFlag}\"}",
                "refCheck",
                STATUS_ACTIVE,
                1,
                "");

        repository.addStep(
                STEP_LLM_INVESTIGATE, "LLM Investigator", "LLM", "llm_investigate", "", "", STATUS_ACTIVE, 1, "");

        // Deterministic Outcome Steps
        repository.addStep(
                "step:outcome-rerun-snapshot",
                "Rerun on New Snapshot",
                "OUTCOME",
                "RERUN_ON_NEW_SNAPSHOT",
                "",
                "",
                STATUS_ACTIVE,
                1,
                "");
        repository.addStep(
                "step:outcome-notify-data-team",
                "Send Report to Data Team",
                "OUTCOME",
                "NOTIFY_DATA_TEAM",
                "",
                "",
                STATUS_ACTIVE,
                1,
                "");
        repository.addStep(
                "step:outcome-ack-continue",
                "Ack Break & Carry On",
                "OUTCOME",
                "ACK_AND_CARRY_ON",
                "",
                "",
                STATUS_ACTIVE,
                1,
                "");
        repository.addStep(
                "step:outcome-wait-retry-feed",
                "Wait & Retry Upstream Feed",
                "OUTCOME",
                "WAIT_AND_RETRY_FEED",
                "",
                "",
                STATUS_ACTIVE,
                1,
                "");
        repository.addStep(
                "step:outcome-ack-maintenance",
                "Ack Maintenance Window Gap",
                "OUTCOME",
                "ACK_EXPECTED_MAINTENANCE_GAP",
                "",
                "",
                STATUS_ACTIVE,
                1,
                "");

        // Entry & Google CEL Transitions (evaluated in ascending priority order)
        repository.addEntryStepEdge("break:NULL_VALUE", "step:check-snapshot", STATUS_ACTIVE);

        repository.addNextEdge(
                "step:check-snapshot",
                "step:outcome-rerun-snapshot",
                "snapshotCheck.nowPopulated == true",
                10,
                STATUS_ACTIVE,
                "");
        repository.addNextEdge("step:check-snapshot", "step:check-ref-data", "default", 99, STATUS_ACTIVE, "");

        repository.addNextEdge(
                "step:check-ref-data",
                "step:outcome-notify-data-team",
                "refCheck.refDataPresent == false",
                10,
                STATUS_ACTIVE,
                "");
        repository.addNextEdge(
                "step:check-ref-data",
                "step:outcome-ack-continue",
                "refCheck.refDataPresent == true && refCheck.internalCorruptionFlag == true",
                20,
                STATUS_ACTIVE,
                "");
        repository.addNextEdge("step:check-ref-data", STEP_LLM_INVESTIGATE, "default", 99, STATUS_ACTIVE, "");

        // Domain Knowledge Graph (Datasets, Fields, Reference & Schedule Dependencies)
        repository.addDataset("ds:orders", "orders", "Order Platform Team");
        repository.addDataset("ds:shipments", "shipments", "Fulfillment Team");
        repository.addDataset("ds:carrier_rates", "carrier_rates", "Logistics Data Team");
        repository.addDataset("ds:product_catalog", "product_catalog", "Catalog Team");
        repository.addDataset("ds:warehouse_schedule", "warehouse_schedule", "Warehouse Ops Team");

        repository.addField("field:orders.shipping_cost", "shipping_cost", false, "carrier_rates");
        repository.addField("field:orders.sku", "sku", false, "product_catalog");
        repository.addField("field:shipments.package_weight", "package_weight", false, "carrier_rates");

        repository.linkDatasetField("ds:orders", "field:orders.shipping_cost");
        repository.linkDatasetField("ds:orders", "field:orders.sku");
        repository.linkDatasetField("ds:shipments", "field:shipments.package_weight");

        repository.linkFieldDependsOn("field:orders.shipping_cost", "ds:carrier_rates");
        repository.linkFieldDependsOn("field:orders.shipping_cost", "ds:warehouse_schedule");
        repository.linkFieldDependsOn("field:orders.sku", "ds:product_catalog");
        repository.linkFieldDependsOn("field:shipments.package_weight", "ds:carrier_rates");

        repository.persist();
    }
}
