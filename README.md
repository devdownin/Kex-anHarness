<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="site/img/brand/supervisor-dark.svg">
  <img src="site/img/brand/supervisor.svg" alt="Argos Supervisor" width="96">
</picture>

# ARGOS Supervisor (`AS-SUP`)

### Monitor. Detect. Correlate. Act.

**Stop asking AI to guess. Give it real tools, governed autonomy, and verifiable evidence.**

[![CI](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml)
[![CodeQL](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/devdownin/Kex-anHarness/badge)](https://scorecard.dev/viewer/?uri=github.com/devdownin/Kex-anHarness)
[![Java 21](https://img.shields.io/badge/Java-21-orange)](pom.xml)
[![Spring Boot 4.2.1](https://img.shields.io/badge/Spring_Boot-4.2.1-6DB33F?logo=springboot&logoColor=white)](pom.xml)
[![Spring AI 2.1.1](https://img.shields.io/badge/Spring_AI-2.1.1-6DB33F)](pom.xml)
[![MCP](https://img.shields.io/badge/MCP-stdio_·_SSE_·_streamable--HTTP-5A45FF)](docs/MCP.md)
[![A2A](https://img.shields.io/badge/A2A-v1.0.1_JSON--RPC_%2B_SSE-0EA5E9)](docs/A2A-ROADMAP.md)
[![Docker Hub](https://img.shields.io/docker/v/compagnonsdudev/kex-agent-ai?logo=docker&logoColor=white&label=Docker%20Hub&sort=semver)](https://hub.docker.com/r/compagnonsdudev/kex-agent-ai)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-F38D18.svg)](LICENSE)

[Website](https://devdownin.github.io/Kex-anHarness/) · [Product Overview](#product-overview) · [Key Capabilities](#key-capabilities) · [AMIS Integration](#amis--monitoring-integration-service) · [ARGOS Ecosystem](#argos-ecosystem) · [Screenshots](#screenshots--demonstrations) · [Quick Start](#quick-start) · [Roadmap](#roadmap) · [Documentation](#documentation) · [Français](README.fr.md)

</div>

---

> **Argos Supervisor** (code `AS-SUP`) is the product name of **Kex / Kex Agent AI** within the [ARGOS suite](#argos-ecosystem). Only the display name changes: the `Kex-anHarness` repository, the `compagnonsdudev/kex-agent-ai` and `ghcr.io/devdownin/kex-agent-ai` images, the `kex.*` settings, and `/api/agent/*` endpoints keep their technical identifiers.

---

## Product Overview

**ARGOS Supervisor (`AS-SUP`)** is the **operational supervision, incident correlation, and human-governed AI execution** pillar of the **ARGOS** suite. Built with **Java 21, Spring Boot 4.2.1, Spring AI 2.1.1, MCP, A2A v1.0.1, and A2UI 1.0**, it turns raw infrastructure and business signals into **evidence-backed diagnostics, structured investigations, and safely approved actions**.

Argos Supervisor combines four tightly integrated layers in a single production-minded runtime:

1. **Governed AI Supervision & Investigation Engine** — correlates alerts, Kafka flows, Prometheus metrics, deployments, and architecture dossiers without inventing numbers or crossing human approval gates.
2. **Design-to-Runtime ARGOS Reconciliation** — ingests canonical RFC 8785 manifests from **Argos Architect**, detects architectural conflicts, generates supervision proposals, and applies approved metrics to **Argos Explorer**.
3. **AMIS v3.0 (Built-in Monitoring Integration Service)** — an opt-in multi-tenant integration engine connecting multiple Prometheus servers (Pull) and Alertmanager/generic webhooks (Push), normalizing variable alert formats safely with RE2/J.
4. **Control Center (`/`) & User Workspace (`/app`)** — zero-build operational web console plus REST & A2A v1.0 APIs powering **Argos Pocket** on Android 15+.

---

## The Challenge

Distributed production platforms face mounting operational overload:

- **Alert noise without operational context.** Alertmanager, multiple Prometheus servers, and third-party webhooks fire fragmented notifications with inconsistent JSON formats and little correlation to business flows or recent deployments.
- **Drift between design intent and live monitoring.** Architecture contracts evolve faster than hand-crafted alerts and metrics; teams discover missing supervision only after an outage.
- **Uncontrolled AI is unacceptable in production.** Generic chatbots hallucinate metrics, leak sensitive payloads, or propose risky mutations with no audit trail, no rollback plan, and no human accountability.

---

## Product Vision

**ARGOS Philosophy: Understand systems. Anticipate incidents. Master complexity.**

ARGOS Supervisor enforces non-negotiable operational invariants (documented in [`docs/PIEGES.md`](docs/PIEGES.md)):

- **Epistemic honesty:** an unreadable state is `UNKNOWN`, a missing measurement is never `0`, a partial scan never proves absence, and an anomaly without a cited tool call is merely an assertion.
- **Humans hold the keys:** nothing written by an LLM reaches a write tool without human approval. Risk tiers (`N0`–`N3`) restrict capabilities monotonically, and `N3` actions are permanently forbidden to the agent even if approved.
- **Verifiable governance:** every decision, proposal, and AMIS parser promotion leaves a tamper-evident SHA-256 chained audit trail, with separation of duties (approver ≠ applier; four-eyes promotion).

---

## Key Capabilities

### Operational Supervision & Human-Governed Autonomy
- **Supervision Cycles & Two-Phase Analysis:** on-demand by default (scheduled runs always guarded by `CycleLock` / `JdbcCycleLock`); optional two-phase `DIAGNOSTIC` → `REASONING` model split; per-capability autonomy & confidence floors; pre-execution `ActionSimulator` and post-execution `ActionVerification`.
- **N0–N3 Risk Governance & Approval Channels:** strict risk levels (`N0` read-only, `N1` reversible low-risk, `N2` human approval + rollback, `N3` forbidden), interactive approvals via Control Center, **Argos Pocket**, Slack (signed interactivity), Microsoft Teams, Email/Gmail, and generic webhooks; structured operator rejection feedback (`RejectionCategory`).
- **Durable Tasks, Bi-Temporal Memory & Skills:** persisted multi-step execution plans, bi-temporal operational memory with 5-channel RRF hybrid recall, session delta deduplication, human-reviewed Agent Skills (`kex://skills`), and charter guardrails.

### Evolution 3 AIOps / SRE Investigation Engine (Opt-in)
- **Checkpointed 14-State Machine (`InvestigationState`):** `INGESTED → TRIAGED → HYPOTHESIZING → INVESTIGATING → EVALUATING → DIAGNOSED → (REMEDIATING | AWAITING_APPROVAL | CONFIRMING) → VERIFYING → CLOSED` (plus `VERIFICATION_FAILED`, `ESCALATED`, `CANCELLED`), checkpointed on disk or PostgreSQL with tenant-scoped call/token/time budgets.
- **Evidence-Computed Hypotheses:** `HypothesisEngine` computes confidence deterministically from recorded tool outputs (never LLM self-reported confidence) and validates provenance against actual tool invocations.
- **3 Memory Compartments & Correlation:** `EpisodicMemory` (`CLOSED` incidents only, scrubbed), `ProceduralMemory` (`APPROVED` runbooks), `SemanticMemory` (topology graph), 1-hop topological/temporal `AlertCorrelator`, Alertmanager v4 webhook intake (`POST /api/agent/investigations/alerts`), deployment & PR impact correlation, and proactive TimesFM forecast breach pre-investigations.

### ARGOS Design-to-Runtime Contract Pipeline
- **Manifest Ingestion & Expected Architecture:** receives RFC 8785 manifests via API, Kafka `argos.manifests.published`, and repository catch-up (recomputing hashes, never trusting them); builds expected architecture snapshots surfacing incompatibilities (`CONSUMER_WITHOUT_PRODUCER`, `SHARED_CONSUMER_GROUP`, etc.).
- **Proposals, Explorer Sync & Prometheus ENF:** one proposal per component/commit approved by an `ADMIN` or declared component owner (never the applier), idempotent reconciliation into **Argos Explorer** with drift reporting, read-only closed-vocabulary (10-metric) Prometheus ENF evaluation, and `kex_argos_*` self-metrics.
- **RAG Knowledge Loop:** scoped lookups in **Argos RAG** (`componentId`/`docType`), `STALE`/`MISSING` documentation freshness monitoring, and scrubbed `argos-rag-doc/v1` export of `CLOSED` post-mortems and `APPROVED` runbooks.

### Multi-Protocol AI Platform (MCP, A2A v1.0.1, A2UI 1.0, Multi-Model Routing)
- **MCP Client & Governed MCP Server:** connects to `stdio`, `SSE`, and `streamable-HTTP` servers (MCP `2025-11-25` & stateless `2026-07-28`) with AES-encrypted config, per-tool policies, `ToolOutputScrubber` PII/secret redaction, and optional opt-in MCP server exposure (`kex.mcp.server.enabled`).
- **A2A v1.0.1 Multi-Agent Interoperability:** governed client registry (`ADMIN`-approved, SSRF-hardened), read-only A2A v1.0 server (`/.well-known/agent-card.json` + `/api/agent/a2a/v1` JSON-RPC 2.0 & SSE), durable delegations, and sequential/parallel MCP+A2A mission orchestration.
- **A2UI 1.0 Deterministic Views:** code-composed UI surfaces (never LLM-generated) for consumer lag, traces, dead letters, Kafka flows, decisions, topology crosscheck, and 11+ Argos Architect audit views.
- **Multi-Model Routing (`RoutingChatModel`):** direct providers (Anthropic, OpenAI, Google Gemini, Mistral AI, OpenRouter, Ollama/vLLM/`llama-server`), 8 task profiles (`CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`), per-endpoint circuit breakers, Canary, and async Shadow Mode A.

---

## AMIS — Monitoring Integration Service

**AMIS v3.0** (`src/main/java/com/kex/agent/amis/`, opt-in via `kex.agent.amis.enabled=false`) is **not a separate user application** — it is a technical integration service embedded inside **Argos Supervisor** that bridges external monitoring stacks into ARGOS:

- **Multi-Prometheus Pull & `PromqlGuard`:** connects to multiple tenant-scoped Prometheus instances with SSRF protection, per-source Resilience4j circuit breakers & bulkheads, AST-style PromQL validation, and mandatory `enforced_label_matchers` injection.
- **Hardened Webhook Push (`202 Accepted`):** ingests Alertmanager v4 and generic JSON alert webhooks with Bearer/Basic or HMAC-SHA256 anti-replay authentication, dual-key secret rotation, payload size/gzip/JSON-depth bounds, rejection registry, and `SCRUBBED_BEFORE_STORE` (default) or AES-256 `ENCRYPTED_RAW` retention.
- **Push/Pull Reconciliation & Alert Lifecycle:** `CycleLock`-guarded reconciliation against Prometheus & Alertmanager `/api/v2/alerts` (`SILENCED`/`INHIBITED`), Watchdog staleness tracking, and 256-stripe monotonic alert lifecycle management.
- **Safe Unknown-Format Normalization (RE2/J DSL):** groups unrecognized JSON payloads by `StructureHash`, provides a linear-time **RE2/J** + RFC 6901 JSON Pointer declarative mapping DSL (`DRAFT → TESTED → SHADOW → ACTIVE → DEPRECATED → RETIRED`) with enforced **four-eyes promotion** and Shadow divergence reports, plus a deterministic structural `DRAFT` mapping proposer (`deterministic-json-pointer-v1` on scrubbed samples — no LLM call yet).
- **Reliable Delivery, Replay & Isolation:** 16-shard leased outbox with optional Kafka relay, bounded two-step `DRY_RUN`/`APPLY` replay, `AlertIntake` bridge (filtering out `SILENCED`/`INHIBITED`/`REPLAY`), Virtual-Thread ENF batch evaluation, **7 isolated AMIS RBAC roles** (`MONITORING_VIEWER`, `MONITORING_OPERATOR`, `MONITORING_ADMIN`, `PARSER_ADMIN`, `RAW_PAYLOAD_READER`, `AUDITOR`, `MONITORING_SERVICE`), SHA-256 chained audit, optional PostgreSQL RLS (`postgres-rls.sql`), and a lazy-loaded 5-tab Control Center UI.

---

## Use Cases

- **Correlating multi-source incidents without alert storms** — Ingest Alertmanager and custom webhooks through AMIS, deduplicate and correlate 1-hop related alerts, cross-check Kafka via Argos Explorer and `DEX`/`POSTMORTEM` docs via Argos RAG, and produce an evidence-backed root-cause hypothesis.
- **Closing the design-to-runtime supervision gap** — Receive signed manifests from Argos Architect, review architectural conflicts, approve metric proposals with role separation, reconcile them into Argos Explorer, and track drift automatically.
- **Governing AI-assisted operations on desktop and mobile** — Inspect pending `N2` actions, planned tool invocations, and investigation hypotheses from the Control Center or **Argos Pocket** (with biometric guard), recording structured rejection reasons for continuous improvement.
- **Orchestrating cross-tool engineering missions** — Combine Argos Explorer, Argos Architect, Argos RAG, and external A2A v1.0 agents inside durable, budgeted, audited workflows.

---

## Why ARGOS

ARGOS Supervisor does **not** replace **Prometheus**, **Alertmanager**, **Grafana**, or **ELK**. It sits above them as a **governed correlation, contract-reconciliation, and investigation layer** that links architecture intent (`AS-ARC`), live data observation (`AS-EXP`), operational knowledge (`AS-RAG`), and mobile SRE governance (`AS-PKT`).

### Scope Boundaries — What ARGOS Supervisor (`AS-SUP`) Does and Does Not Do

| ARGOS Supervisor (`AS-SUP`) **does** | ARGOS Supervisor (`AS-SUP`) **does not** |
|---|---|
| Correlate alerts, run checkpointed SRE investigations, enforce `N0`–`N3` autonomy & SHA-256 chained audit | Replace Prometheus TSDB storage, Alertmanager routing infrastructure, or Kafka brokers |
| Reconcile Argos Architect manifests, govern proposals, and push approved metrics to Argos Explorer | Perform static source-code AST analysis or generate DAT/DAA/DEX dossiers (handled by **Argos Architect**) |
| Integrate multiple Prometheus & Alertmanager/webhook sources via built-in **AMIS v3.0** | Execute Flink SQL queries directly against Kafka topics (delegated read-only to **Argos Explorer**) |
| Expose REST, MCP (opt-in), and A2A v1.0.1 APIs for the Control Center and **Argos Pocket** | Run local document indexing or QLoRA/DPO model fine-tuning (handled by **Argos RAG**) |

---

## ARGOS Ecosystem

Argos Supervisor is one of the **six** applications in the [ARGOS suite](https://devdownin.github.io/Argos/), designed to verify that what runs in production matches what the architecture intended. Each application also works standalone.

| Application | Code | Role in the Suite | Links |
|---|---|---|---|
| **Argos Portal** | `AS-PTL` | **Entry point.** Showcases the suite, hosts shared UI & canonical contracts, and starts the Compose stack | [Site](https://devdownin.github.io/Argos/) · [Repo](https://github.com/devdownin/Argos) |
| **Argos Architect** | `AS-ARC` | **Design.** Documents and audits architecture from code and exports signed supervision manifests | [Site](https://devdownin.github.io/myarchitect/) · [Repo](https://github.com/devdownin/myarchitect) |
| **Argos Explorer** | `AS-EXP` | **Observation.** Explores Kafka in Flink SQL, traces flows, forecasts metrics, and serves read-only MCP | [Site](https://devdownin.github.io/Kafkaexplorer/) · [Repo](https://github.com/devdownin/Kafkaexplorer) |
| **Argos Supervisor** *(this repo)* | `AS-SUP` | **Supervision.** Human-governed AI supervision agent, investigation engine, manifest reconciliation, and **AMIS** integration | [Site](https://devdownin.github.io/Kex-anHarness/) · [Repo](https://github.com/devdownin/Kex-anHarness) |
| **Argos RAG** | `AS-RAG` | **Knowledge.** 100% local cited document RAG, QLoRA/DPO fine-tuning, governed OpenAI gateway, and read-only MCP | [Site](https://devdownin.github.io/SpectraLLM/) · [Repo](https://github.com/devdownin/SpectraLLM) |
| **Argos Pocket** | `AS-PKT` | **Mobile SRE cockpit.** Native Android 15+ client for Argos Supervisor (REST & A2A v1.0) | [Site](https://devdownin.github.io/kex-pocket/) · [Repo](https://github.com/devdownin/kex-pocket) |

<!-- ecosystem:start -->
## 🧩 Ecosystem

Three open-source projects, published under the same Docker Hub namespace, each usable on its own and wired to the others through MCP:

| Project | What it does | Image | License |
|---|---|---|---|
| [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) | Explore Kafka, query it in Flink SQL, audit it with AI — and serve it to agents as a read-only MCP server | [`compagnonsdudev/kafkaexplorer`](https://hub.docker.com/r/compagnonsdudev/kafkaexplorer) | AGPL-3.0-or-later |
| [Argos RAG](https://github.com/devdownin/SpectraLLM) | Turn your documents into a private, fine-tuned AI — local RAG, fine-tuning, and an MCP server over the corpus | [`compagnonsdudev/spectrallm`](https://hub.docker.com/r/compagnonsdudev/spectrallm) | AGPL-3.0-or-later |
| **Argos Supervisor** *(this project)* | A governed AI agent that works through MCP tools — supervision, human approvals, audit trail | [`compagnonsdudev/kex-agent-ai`](https://hub.docker.com/r/compagnonsdudev/kex-agent-ai) | GPL-3.0-or-later |

How they fit: Argos Supervisor reads Kafka through Argos Explorer's MCP server and searches documents through Argos RAG's; Argos Explorer can use Argos RAG as its private LLM provider.

**All three together**, from published images — nothing is built:

```bash
git clone https://github.com/devdownin/Kafkaexplorer.git && cd Kafkaexplorer
docker compose -f compose/spectra-hub.yml -f compose/spectra-hub.mcp.yml \
  -f compose/ecosystem.yml up -d
```

Ports, one plan for the three: **8080** Argos Explorer · **8081** Argos Supervisor · **8088** / **8089** Argos RAG UI / API · **9092** Kafka. Argos RAG's own stack keeps 80 / 8080 when it runs alone; `SPECTRA_UI_PORT=8088 SPECTRA_API_PORT=8089` puts it beside the other two.
<!-- ecosystem:end -->

---

## Architecture Overview

```mermaid
flowchart LR
    subgraph Upstream["External Monitoring & ARGOS Contracts"]
        PROM["Prometheus Server(s)"]
        AM["Alertmanager /<br/>Custom Webhooks"]
        ARC["Argos Architect (AS-ARC)<br/>Manifests · MCP · 14 Skills"]
        EXP["Argos Explorer (AS-EXP)<br/>Read-only MCP · Metrics"]
        RAG["Argos RAG (AS-RAG)<br/>Read-only MCP · Freshness"]
    end

    subgraph SUP["Argos Supervisor (AS-SUP) — Java 21 · Spring Boot 4.2.1 · :8081"]
        AMIS["AMIS v3.0 Module (opt-in)<br/>PromqlGuard · Webhook Push · RE2/J DSL<br/>Push/Pull Reconciler · Sharded Outbox"]
        CORE["Supervision &amp; Evolution 3 Engine<br/>14-State Investigations · Proposals<br/>RoutingChatModel · N0–N3 Governance"]
        UI["Control Center (/) · Workspace (/app)<br/>REST · A2A v1.0.1 · A2UI 1.0"]
        AMIS -- "AlertIntake bridge &amp; ENF" --> CORE
        CORE --- UI
    end

    subgraph Clients["Operators &amp; Notification Channels"]
        PKT["Argos Pocket (AS-PKT)<br/>Android 15+ REST &amp; A2A"]
        CH["Slack · Teams · Email · Webhooks"]
    end

    PROM -- "Read-only PromQL" --> AMIS
    AM -- "Push webhooks &amp; /api/v2/alerts" --> AMIS
    AM -- "POST /api/agent/investigations/alerts" --> CORE
    ARC -- "RFC 8785 manifests &amp; MCP" --> CORE
    EXP -- "MCP read-only" --> CORE
    CORE -- "Approved metric reconciliation" --> EXP
    RAG -- "MCP read-only &amp; freshness" --> CORE
    CORE -- "CLOSED postmortems &amp; runbooks" --> RAG
    PKT -- "REST &amp; A2A v1.0" --> UI
    CORE -- "Approvals &amp; alerts" --> CH
```

---

## Screenshots & Demonstrations

**Operations Control Center (`/`)** — global supervision state, supervised processes, live alerts, and pending governed decisions.
![Argos Supervisor Control Center — Operations Overview](site/img/overview.png)

**AMIS v3.0 Supervision (`#/monitoring`)** — multi-tenant Prometheus Pull & Alertmanager/webhook Push sources, health strip, and `PromqlGuard` diagnostic console.
![Argos Supervisor — AMIS v3.0 Monitoring Integration](site/img/amis.png)

<details>
<summary><strong>More Control Center screens — Investigations (Evolution 3), Decisions &amp; ARGOS Proposals, Streams &amp; Integrations</strong></summary>

**Evolution 3 Investigations (`#/investigations`)** — checkpointed 14-state machine, harness-computed hypothesis confidence, and tool evidence provenance.
![Argos Supervisor — Evolution 3 Investigations](site/img/investigations.png)

**Decisions &amp; ARGOS Proposals (`#/decisions`)** — pending governed actions alongside RFC 8785 manifest proposals and measurable NFRs.
![Argos Supervisor — Decisions and ARGOS Proposals](site/img/proposals.png)

**Streams &amp; Integrations** — connected Kafka cluster view via Argos Explorer MCP, discovered tools, and read-only governance status.
![Argos Supervisor — Streams and MCP Integrations](site/img/integrations.png)

</details>

<details>
<summary><strong>Architecture &amp; internal mechanism diagrams (French technical visuals in docs/images/)</strong></summary>

- [`docs/images/architecture-vue-ensemble.png`](docs/images/architecture-vue-ensemble.png) — Global runtime architecture
- [`docs/images/parcours-gouverne-outils.png`](docs/images/parcours-gouverne-outils.png) — Governed tool invocation pipeline
- [`docs/images/memoire-4-couches-bitemporelle.png`](docs/images/memoire-4-couches-bitemporelle.png) — 4-layer bi-temporal memory
- [`docs/images/rappel-hybride-rrf-5-canaux.png`](docs/images/rappel-hybride-rrf-5-canaux.png) — 5-channel RRF hybrid recall
- [`docs/images/delta-et-capability-tier.png`](docs/images/delta-et-capability-tier.png) — Session delta deduplication & capability tiers
- [`docs/images/gouvernance-skills-sim-consolidation.png`](docs/images/gouvernance-skills-sim-consolidation.png) — Skills governance, SIM & consolidation

</details>

---

## Quick Start

### Docker Compose (Four-Service Reference Stack)

Launches **Apache Kafka 4.4.0** (KRaft), **Argos Explorer** (`:8080`), **Argos Architect MCP** (`:8090`), and **Argos Supervisor** (`:8081`):

```bash
git clone https://github.com/devdownin/Kex-anHarness.git && cd Kex-anHarness
cp .env.example .env        # set KEX_AGENT_API_KEY, EXPLORER_MCP_AUTH_TOKEN, and your LLM provider key
docker compose up -d
```

Open **`http://localhost:8081`** (Control Center) or **`http://localhost:8081/app`** (User Workspace).

### Local Build & Verification (JDK 21+)

```bash
./mvnw spring-boot:run      # starts Argos Supervisor on port 8081
./mvnw verify               # format (Spotless), licenses, tests, JaCoCo (85% instr / 70% branch), CycloneDX SBOM
```

---

## Configuration & Integration

### Key API Surface

| Domain | Endpoints |
|---|---|
| **Chat & Streaming** | `POST /api/agent/chat`, `/api/agent/chat/structured`, `/api/agent/chat/stream` (SSE) |
| **Supervision & Decisions** | `GET /api/agent/supervision/{overview,status,alerts,decisions,risks,audit,history,performance}`, `POST .../decisions/{id}/{approve,reject}` |
| **ARGOS Contracts** | `/api/agent/supervision/manifests`, `/architecture/snapshots`, `/proposals`, `/sync/drift`, `/sync/doc-freshness`, `/requirements` |
| **Investigations (Evol. 3)** | `/api/agent/investigations`, `/api/agent/investigations/{id}/{run,confirm}`, `POST /api/agent/investigations/alerts` |
| **AMIS v3.0 (Opt-in)** | `/api/v1/monitoring/{sources,formats,replay-jobs,requirements/evaluate}`, `POST /api/v1/ingestion/webhooks/{endpointId}` |
| **A2A v1.0.1 & MCP** | `GET /.well-known/agent-card.json`, `POST /api/agent/a2a/v1`, `/api/agent/mcp/**`, `GET /api/agent/whoami` |

### Opt-in Feature Flags & Security Posture

- Every autonomous, external-integration, and server capability ships **disabled by default** (`kex.agent.investigation.enabled=false`, `kex.agent.amis.enabled=false`, `kex.a2a.server.enabled=false`, `kex.ui.a2ui.enabled=false`, `kex.mcp.server.enabled=false`).
- Supports **API key**, **OIDC/JWT** (`spring.security.oauth2.resourceserver.jwt.*`, Keycloak realm role mapping via `kex.agent.oidc.*`), and outbound OAuth 2.1 `client_credentials` token acquisition.
- CSRF stays enabled outside `/api/**`; Prometheus scrape endpoint `/actuator/prometheus` requires the `METRICS` role; PostgreSQL profile (`shared-memory`) enables Flyway (`V1`–`V24`), JDBC `CycleLock`, and optional AMIS RLS.
- Optional Compose overlays in `compose/`: `compose/smoke.yml`, `compose/spectrallm.yml` (Argos RAG MCP).

---

## Technology Stack

| Layer | Verified Technologies (`pom.xml`) |
|---|---|
| **Runtime & Framework** | Java `21`, Spring Boot `4.2.1` (Tomcat `11.0.29`), Spring AI `2.1.1` (Anthropic, OpenAI/OpenRouter/Gemini/Mistral/local, MCP, ChatMemory, VectorStore) |
| **Resilience & Safety** | Resilience4j `2.4.0` (circuit breaker, retry, bulkhead), Google `re2j` `1.8` (linear-time AMIS regex), NetworkNT JSON Schema Validator `3.0.9`, Spring Security OAuth2 Resource Server |
| **Data & Messaging** | PostgreSQL + Flyway (`24` migrations `V1`–`V24`), `kafka-clients` (no `spring-kafka`), optional `VectorStore` |
| **Protocols & UI** | MCP `2025-11-25` & `2026-07-28`, A2A `v1.0.1` (JSON-RPC 2.0 + SSE), A2UI `1.0`, Springdoc OpenAPI `3.3.0`, zero-build modular JS/CSS console |
| **Observability & Quality** | Micrometer Prometheus, OpenTelemetry OTLP bridge, CycloneDX SBOM `2.9.3`, Spotless `3.12.0`, JaCoCo `0.8.16` (enforced 85% instructions / 70% branches) |

---

## Roadmap

| Status | Milestone |
|---|---|
| **Implemented** | Core governed AI agent, MCP client (`2025-11-25` & `2026-07-28`) & opt-in server, `RoutingChatModel` (8 profiles, Canary, Shadow Mode A), A2A `v1.0.1` client/registry/read-only server/orchestrator, A2UI `1.0` deterministic views, Control Center & `/app` Workspace |
| **Implemented** | Human-governed supervision (`N0`–`N3`, SHA-256 audit, Slack/Teams/Email/webhooks, structured rejection feedback), durable tasks, bi-temporal memory & 5-channel RRF recall, ARGOS contract loop (manifests, architecture snapshots, proposals, Explorer `metricsync`, Prometheus ENF, RAG freshness & feedback export) |
| **Implemented** | Evolution 3 Phases 1, 2 & 3a (14-state checkpointed `InvestigationRunner`, computed `HypothesisEngine`, 3 memory compartments, 1-hop alert correlation, Alertmanager v4 webhook, TimesFM proactive pre-investigations) and **AMIS v3.0 core** (Lots 1–5: multi-Prometheus Pull + `PromqlGuard`, hardened webhook Push, Push/Pull reconciler, RE2/J DSL + four-eyes + Shadow, deterministic `DRAFT` proposer, 16-shard outbox, bounded replay, `AlertIntake` bridge, 7 AMIS RBAC roles) |
| **In Progress** | Evolution 3 real-LLM `bench-single` evaluation & MTTI instrumentation; Model Routing `Looped-Qwen3.8-27B` live hardware evaluation |
| **Planned** | Evolution 3 specialized SRE sub-agents (`kafka`/`app`/`database`/`kubernetes`) & N0/N1 remediation with `T+5m`/`T+15m` verification; A2A P3 organization catalog & third-party SDK interop tests; AMIS industrial extensions (S3 raw payload object store, PostgreSQL monthly partitioning, LLM-assisted mapping generation, 200 notif/s load/chaos tests) |
| **Under Consideration** | Explorer-native MCP A2UI views (Phase 4), in-chat approval actions (A2UI S3), OpenTelemetry trace topology enrichment for `SemanticMemory` |

---

## Documentation

| Guide | Topic |
|---|---|
| [`docs/GUIDE-COMPLET-AGENT.md`](docs/GUIDE-COMPLET-AGENT.md) | Complete pedagogical & architectural guide |
| [`docs/ARCHITECTURE-LOGICIELLE.md`](docs/ARCHITECTURE-LOGICIELLE.md) · [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Component-by-component software map & ADR decision log |
| [`docs/PIEGES.md`](docs/PIEGES.md) | Non-negotiable engineering invariants & domain pitfalls |
| [`docs/CONFIGURATION.md`](docs/CONFIGURATION.md) | Exhaustive property & environment variable reference |
| [`docs/ARGOS-SUPERVISION-AMIS.md`](docs/ARGOS-SUPERVISION-AMIS.md) | AMIS v3.0 application supervision & integration specification |
| [`docs/EVOLUTION-3-AIOPS-ROADMAP.md`](docs/EVOLUTION-3-AIOPS-ROADMAP.md) | Evolution 3 AIOps/SRE investigation engine & `BENCH-SCN-001` |
| [`docs/MCP.md`](docs/MCP.md) · [`docs/CARTE-OUTILS.md`](docs/CARTE-OUTILS.md) · [`docs/TOOL-CONTROLS.md`](docs/TOOL-CONTROLS.md) | MCP servers, 4 tool families & safety controls |
| [`docs/A2A-ROADMAP.md`](docs/A2A-ROADMAP.md) · [`docs/A2UI-ROADMAP.md`](docs/A2UI-ROADMAP.md) · [`docs/MODEL-ROUTING-ROADMAP.md`](docs/MODEL-ROUTING-ROADMAP.md) | A2A v1.0.1, A2UI 1.0 & Multi-Model Routing specs |
| [`docs/HARNESS-CONTEXT.md`](docs/HARNESS-CONTEXT.md) · [`docs/DURABLE-TASKS.md`](docs/DURABLE-TASKS.md) · [`docs/OBSERVABILITE.md`](docs/OBSERVABILITE.md) | Context compaction, durable tasks, metrics, traces & audit |
| [`SECURITY.md`](SECURITY.md) · [`CHANGELOG.md`](CHANGELOG.md) | Security policy & release history |

---

## Contributing

See [`CONTRIBUTING.md`](CONTRIBUTING.md), [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md), and [`AGENTS.md`](AGENTS.md). Before opening a PR, run `./mvnw spotless:apply`, `./mvnw verify`, and the documentation checks (`python3 scripts/check-readme-parity.py && python3 scripts/check-ecosystem.py && python3 scripts/check-repository-links.py`).

---

## License & Project Status

- **Status:** Active open-source development (`0.6.1-SNAPSHOT`, 630 main Java files, 359 test suites, enforced 85% instruction / 70% branch coverage).
- **License:** **GNU General Public License v3.0 or later** (`GPL-3.0-or-later`) — see [`LICENSE`](LICENSE).
