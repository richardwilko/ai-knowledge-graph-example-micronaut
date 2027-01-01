# Data Break Triage Knowledge Graph

A local, multi-JVM prototype of an **AWS-ready Data Break Triage Knowledge Graph** — demonstrating how to move from an expensive, non-deterministic LLM prompt to a **versioned, data-driven deterministic graph** with **bounded LLM fallback**, **decoupled AI playbook evolution**, and **human-in-the-loop approval**.

---

## Why This Pattern?

When a data quality system detects an inconsistency (e.g. `orders.shipping_cost` is unexpectedly `null`), most root causes are repeatable:
- **Timing / late-arriving snapshot** → rerun on the newer snapshot
- **Missing reference data** (`product_catalog`) → send report to Data Team
- **Internal bad payload** → ack the break and carry on
- **Upstream partner feed outage** → wait and retry feed
- **Planned maintenance window** → ack expected maintenance gap

Sending every break to a large LLM prompt + MCP tools is **expensive** and **non-deterministic**. Instead:
1. **Known breaks** walk a versioned graph of generic **`MCP_TOOL`** steps + **Google CEL** edge predicates → **0 LLM calls, milliseconds, 100% reproducible**.
2. **Novel breaks** fall through to a bounded **`LLM`** node, which uses read-only MCP tools/resources to diagnose the break and recommend an immediate outcome.
3. **Playbook Evolution (decoupled from execution)** analyzes completed LLM runs, proposes a new deterministic `MCP_TOOL` step + CEL edge, **validates and dry-runs it live against the MCP server** (with self-correction retries), and stages it as `status = PROPOSED` (dashed amber on the graph).
4. **Human approval** promotes `PROPOSED → ACTIVE` and bumps the playbook version (`v1 → v2`) with **zero Java deploys** — turning future occurrences into **0-LLM-call** deterministic runs.

---

## Architecture (3 JVMs Locally → AWS Production)

```mermaid
flowchart LR
  UI["Web UI & Control Panel<br/>:8080 & :8080/control-panel"] --> Control["Control Plane JVM<br/>TinkerGraph · Artemis :61616 · H2 :9092"]
  Control -->|"JMS triage-fast-queue / triage-llm-queue"| Worker["Stateless Worker JVM (:8082)<br/>MCP_TOOL · Google CEL · LLM"]
  Worker -->|"MCP Streamable HTTP /mcp"| MCP["Standalone MCP Server JVM (:8081)<br/>@Tool & @Resource"]
  Worker -->|"H2 TCP :9092"| Control
  Worker -->|"LangChain4j @AiService"| Ollama["Local Ollama<br/>qwen3.5:4b"]
```

| Local Component | Production AWS Equivalent |
| --- | --- |
| Embedded **Apache TinkerPop 3.7 TinkerGraph** | **Amazon Neptune** (Gremlin 3.7, zero lambdas) |
| Embedded **ActiveMQ Artemis JMS** (`triage-fast-queue`, `triage-llm-queue`) | **Amazon SQS** |
| Embedded **H2 TCP Server** + **Micronaut SQL (HikariCP)** | **Amazon DynamoDB** (with TTL + S3 archive) |
| **Micronaut MCP Server** (`/mcp`) | Team-owned internal **MCP Servers** |
| **Micronaut LangChain4j** + **Ollama (`qwen3.5:4b`)** | **Micronaut LangChain4j** + **Amazon Bedrock** |

---

## Graph Schema (Neptune-Compatible TinkerPop 3.7)

- **Vertices**
  - `BreakType` — Entry point for a break class (e.g. `NULL_VALUE`).
  - `Step` — Playbook node with `kind` (`MCP_TOOL` | `LLM` | `OUTCOME`), `toolName`, `argsTemplate`, `saveAs`, `status` (`ACTIVE` | `PROPOSED` | `ARCHIVED`), and `version`.
  - `Dataset` / `Field` — Lightweight Domain Knowledge Graph (`orders`, `shipments`, `carrier_rates`, `product_catalog`, `warehouse_schedule`) queried by the LLM for lineage/ownership context.
  - `BreakRun` — Lightweight completion audit vertex (`dataset`, `field`, `outcome`, `mcpCalls`, `llmCalls`, `playbookVersion`). Full transient run payloads live in H2/DynamoDB.
  - `Proposal` — Human-reviewable AI graph update (`PENDING` | `APPROVED` | `REJECTED`).
- **Edges**
  - `BreakType -[:ENTRY_STEP { status }]-> Step`
  - `Step -[:NEXT { expr, priority, status, proposalId }]-> Step` (`expr` is a sandboxed **Google CEL** predicate or `default`)
  - `Dataset -[:HAS_FIELD]-> Field`, `Field -[:DEPENDS_ON]-> Dataset`
  - `BreakRun -[:VISITED]-> Step`, `BreakRun -[:CREATED_PROPOSAL]-> Proposal`

---

## Quick Start

### Prerequisites
- **Java 25**
- **Ollama** running locally with `qwen3.5:4b`:
  ```bash
  ollama pull qwen3.5:4b
  ```

### Run the 3-JVM Distributed Cluster
```bash
./gradlew run
```

`ClusterLauncher` boots all 3 Micronaut JVMs with color-coded console logs:
- **`[control]`** (`:8080`) — Web UI, Control Plane API, Micronaut Control Panel (`/control-panel`), TinkerGraph, Artemis Broker (`:61616`), H2 TCP Server (`:9092`)
- **`[mcp-server]`** (`:8081`) — Standalone Micronaut MCP Server (`http://localhost:8081/mcp`)
- **`[worker]`** (`:8082`) — Stateless JMS worker consuming `triage-fast-queue` and `triage-llm-queue`

Press `Ctrl+C` to stop all 3 JVMs cleanly.

---

## Try the Flywheel

Open **http://localhost:8080**:

1. **Deterministic runs (0 LLM calls)**: Click **Late Snapshot**, **Missing Ref Data**, or **Internal Bad Data**. Watch the Mermaid flowchart highlight the exact green path; click any highlighted node to inspect its MCP inputs, raw JSON output, and matched CEL expression.
2. **Novel break (LLM fallback)**: Click **Novel: Upstream Feed Down** (or **Novel: Maintenance Window**). Execution falls through to `LLM Investigator`, which reads MCP runbook/schema resources and calls read-only MCP tools to diagnose the break — without mutating the graph.
3. **Decoupled Proposal + Live Dry-Run Validation**: Click **✨ Propose Graph Update from This Run**. `GraphProposalService` generates a new `MCP_TOOL` step + CEL expression, validates its schema & CEL syntax, dry-runs it live against `/mcp` (self-correcting up to 3 attempts), and displays the verified update in dashed amber on the graph.
4. **Human Approval → v2**: Open the **Proposals** tab and click **✓ Approve & Promote**. The playbook bumps to **v2**.
5. **Re-run deterministically**: Click **Novel: Upstream Feed Down** again — it now resolves via `/mcp` in milliseconds with **0 LLM calls**.

You can also open **http://localhost:8080/control-panel** to inspect the HikariCP datasource and query the H2 `triage_runs` table directly via Micronaut Control Panel.

---

## API Reference

| Method | Endpoint | Description |
| --- | --- | --- |
| `GET` | `/api/status` | Engine status, playbook version, step/run/proposal counts |
| `GET` | `/api/graph?includeDomain=false` | Active & proposed graph snapshot (plus optional domain KG) |
| `POST` | `/api/triage/run` | Queue a `BreakEvent` onto `triage-fast-queue` (returns `runId`) |
| `GET` | `/api/triage/runs/{runId}` | Poll live run state & per-hop input/output trace from H2 |
| `GET` | `/api/runs` | Recent break runs |
| `GET` | `/api/proposals` | List pending, approved, and rejected proposals |
| `POST` | `/api/proposals/generate/{runId}` | Run the decoupled Playbook Evolution & dry-run validation loop |
| `POST` | `/api/proposals/{id}/approve` | Promote `PROPOSED → ACTIVE` and bump `playbookVersion` |
| `POST` | `/api/proposals/{id}/reject` | Drop `PROPOSED` nodes/edges |
| `POST` | `/api/graph/reset` | Reset graph to v1 seed and clear H2 run state |
| `GET` | `/api/mcp/tools` | Live MCP `tools/list` from the MCP server |
| `GET` | `/api/mcp/resources` | Live MCP `resources/list` from the MCP server |
| `POST` | `/mcp` | Micronaut MCP Server Streamable HTTP JSON-RPC endpoint (`:8081`) |

---

## Switching to AWS Neptune & Bedrock

- **Neptune**: Set `kg.graph.mode=neptune` and `kg.graph.neptune-host=<cluster-endpoint>` in [application.properties](file:///home/richardw/demo/src/main/resources/application.properties). All Gremlin traversals use standard TinkerPop 3.7 steps with no Java lambdas.
- **Bedrock**: Swap `micronaut-langchain4j-ollama` for `micronaut-langchain4j-bedrock` in [build.gradle.kts](file:///home/richardw/demo/build.gradle.kts) and configure Bedrock properties — `@AiService` interfaces remain unchanged.

---

## Development & Formatting

This project uses **Spotless** (`palantirJavaFormat` + whitespace hygiene):

```bash
./gradlew spotlessApply check
```
