# Argos Supervisor

> Works with any MCP server; part of the [ARGOS suite](https://devdownin.github.io/Argos/).

**Governed AI agent with MCP tools, AMIS v3.0 multi-Prometheus & Alertmanager monitoring, task-based multi-model routing, A2A v1.0.1 multi-agent orchestration, supervision and human approvals.** It watches your integration
processes — Kafka out of the box, plus Prometheus and Alertmanager when AMIS is enabled — explains what it sees, and asks a named human before it acts,
every decision carrying its confidence, its evidence and an audit trail.

Built on Spring Boot 4 / Spring AI 2, Java 21. Ships with a browser console (the **Control Center**)
served by the agent itself, no build step and no CDN. The console manages MCP connections at runtime,
shows session activity and lifecycle, and lets you call tools, read resources and fill parameterized
resource templates.

- **Source, issues and full documentation:** https://github.com/devdownin/Kex-anHarness
- **Licence:** GPL-3.0-or-later

## Tags

| Tag | What it is |
|---|---|
| `latest` | Most recent stable release |
| `x.y.z` | An exact release — what you pin in production |
| `x.y` / `x` | The newest patch of that minor / major line — moves with each release |
| `sha-<short>` | A single commit, kept for traceability |
| `edge` | The latest manual build from `main` — never a release |

Pre-releases get neither `latest` nor the moving `x.y` / `x` tags — a `docker pull` without a tag should not bring back code nobody
has finished judging.

The same tags are mirrored to `ghcr.io/devdownin/kex-agent-ai`.

`linux/amd64` only: an arm64 image would mean QEMU and an emulated Maven build, an order of magnitude
more build time. Each image ships an SBOM, and is scanned for vulnerabilities **before** it is
pushed — the scan runs on a locally loaded build, so a vulnerable image is never published first and
judged afterwards. After the push it is pulled back from the registry and started, because a
successful push says the layers left, not that the manifest is servable.

## Quick start

Against an Argos Explorer you already run:

```bash
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... \
  -e KEX_AGENT_API_KEY="$(openssl rand -hex 32)" \
  -e KAFKA_EXPLORER_URL=http://host.docker.internal:8080 \
  compagnonsdudev/kex-agent-ai:latest
```

Then open **http://localhost:8081** and paste the same bearer once — it lives in `sessionStorage`
and never leaves the browser. On a fresh install the first screen is a setup checklist that names
what is still missing — model key, a *reachable* MCP server, declared processes — and **Run now**
stays disabled, with its reason, until an analysis cycle can actually succeed. Or talk to the API directly:

```bash
curl -X POST localhost:8081/api/agent/chat \
  -H "Authorization: Bearer $KEX_AGENT_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"message":"List the topics whose name starts with demo. and tell me which ones are empty."}'
```

The whole stack — Kafka 4.4 (KRaft), Explorer with its MCP server on, and this agent wired to it —
is one `docker compose up` away from
[the repository](https://github.com/devdownin/Kex-anHarness#-quick-start).

## The Control Center, supervision first

On images built from a release **after 0.60.0**, the console is reorganised around supervision
(the console is in French). Navigation reads in three groups — *Supervision*, *Analyse & action*,
*Système* — and the filtered screens keep the period and process you picked, in their address too:

| Screen | What a supervisor reads there |
|---|---|
| **Centre d'opérations** | Overall state, what needs a human, predicted breaches; the setup checklist folds to one line while an anomaly or an approval is waiting |
| **Incidents & anomalies** | Symptoms, evidence, decisions and timeline on one screen. Processes hit in the same cycle form a *Regroupement corrélé* (correlated grouping) — never an established incident. Alerts are a tab here: take one, leave a note or hand it over (from 0.90.0) |
| **Supervision AMIS** *(opt-in)* | Lazy-loaded five-tab monitoring workspace: multi-Prometheus/Alertmanager sources & secret rotation, canonical alerts & Push/Pull reconciliation, quarantine/replay & `DRAFT` mapping proposer, RE2/J DSL four-eyes workshop & Shadow reports, and guided PromQL console |
| **Investigations** | The confidence threshold, what holds each hypothesis back, every cited piece of evidence counted or set aside with its reason, and similar closed incidents (opt-in) |
| **Flux & intégrations** | The Kafka cluster first — a topic opens as producers → topic → consumer groups → downstream services, each marked declared or observed; then MCP connections and A2A peers |
| **Applications & services** | Per-process state, delay and coverage, plus declared services and their dependencies |
| **Décisions & approbations** | Each decision with its evidence, confidence and N0–N3 risk level; where you approve, the exact parameters sent to the tool and what approving triggers, in plain words |

**One risk scale, N0–N3**, for MCP tools and approvals alike. A level only ever restricts: an
action declared `N2` is never run by the agent on its own, `N3` is blocked even once approved. An
unannotated tool is *unclassified*, never given a level. Declare a capability's level with
`kex.agent.supervision.actions.<CAPABILITY>.risk` — for instance through `SPRING_APPLICATION_JSON`.

**Answers you can read at a glance (from 0.90.0).** With `KEX_UI_A2UI_ENABLED=true`, tables and charts built by code from
the tool results appear below the chat answers: topic activity, metrics and forecasts, cluster health, consumer
diagnosis, SQL and document passages. `KEX_UI_A2UI_EXPLORER_BASE_URL` adds a link to the matching Argos Explorer page.

## Application monitoring integration (AMIS v3.0)

Opt-in (`KEX_AGENT_AMIS_ENABLED=true`, off by default), **AMIS v3.0** turns Argos Supervisor into a multi-tenant Prometheus, Alertmanager and generic-webhook monitoring hub without loosening any security boundary:

- **Hardened Push & Pull** — 128-bit opaque webhook endpoints (`POST /api/v1/ingestion/webhooks/{endpointId}`) with zero-downtime dual-key rotation and HMAC-SHA256 anti-replay (`202 Accepted`), SSRF & `Redirect.NEVER` protection on outbound Pull, `PromqlGuard` AST rewriting injecting `enforced_label_matchers`, per-source Resilience4j circuit breakers (`amis-prom-*`) and Push/Pull reconciliation behind a distributed `CycleLock`.
- **ReDoS-free declarative DSL & four-eyes governance** — RFC 6901 JSON Pointer extraction + whitelisted transforms on linear-time **RE2/J**, strict `DRAFT → TESTED → SHADOW → ACTIVE` lifecycle preventing self-promotion, compiled parser caching, and an assisted `DRAFT` mapping proposer (`POST /api/v1/monitoring/formats/unknown/{hash}/propose-mapping`) built from scrubbed `<tool_result trust="untrusted">` samples.
- **Deterministic lifecycle, sharded Outbox & Supervisor bridge** — 256-stripe locking per `(tenantId, canonicalKey)`, 16-shard leased outbox with optional Kafka relay (`KEX_AGENT_AMIS_KAFKA_ENABLED=true`), `AmisAlertIntakeBridge` forwarding `ALERT_FIRING` / `ALERT_RESOLVED` to `AlertIntake` while ignoring `SILENCED`, `INHIBITED` and `REPLAY` events, and `AmisPrometheusClientAdapter` + Virtual-Thread parallel ENF evaluation (`NaN`/empty never becomes `0` or `OK`).
- **Six isolated RBAC roles & PostgreSQL support** — `MONITORING_VIEWER`, `MONITORING_OPERATOR`, `MONITORING_ADMIN`, `PARSER_ADMIN`, `RAW_PAYLOAD_READER` (audited raw reads) and `MONITORING_SERVICE`, backed by Flyway migrations `V23`–`V24` under `shared-memory` and aggregate SQL counts without N+1 queries.

```bash
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... \
  -e KEX_AGENT_API_KEY="$(openssl rand -hex 32)" \
  -e KEX_AGENT_AMIS_ENABLED=true \
  -e KEX_AGENT_AMIS_ALLOWED_PRIVATE_HOSTS=prometheus.internal,alertmanager.internal \
  compagnonsdudev/kex-agent-ai:latest
```

[Full AMIS v3.0 specification](https://github.com/devdownin/Kex-anHarness/blob/main/docs/ARGOS-SUPERVISION-AMIS.md) · [AMIS configuration](https://github.com/devdownin/Kex-anHarness/blob/main/docs/CONFIGURATION.md#supervision-applicative-amis-kexagentamis) · [AMIS Prometheus metrics](https://github.com/devdownin/Kex-anHarness/blob/main/docs/OBSERVABILITE.md#supervision-applicative-amis-argos_amis_).

## Memory, hybrid recall & harness performance

- **Session deduplication (`KEX_AGENT_HARNESS_DELTA_ENABLED=true`)** — omits unchanged durable-context blocks (charter, verified summaries, approved skills) on follow-up turns via SHA-256 tracking (>60% durable-context character reduction on multi-turn dialogues), with on-demand re-read (`read_delivered_context`) and automatic reset after compaction.
- **Bi-temporal memory & 5-channel RRF recall** — operational fact conflict detection + `asOf` historical reads (`V22`), weighted 5-channel Reciprocal Rank Fusion (lexical, vector with transparent fallback, topology BFS, temporal, runbook guardrail) steered by `QueryIntentRouter`, and `CapabilityTier` (`SMALL_LOCAL` / `MID` / `FRONTIER`) context shaping.
- **Governed consolidation & SIM promotion gate** — four deterministic passes (`ADMIN` on-demand: quasi-duplicates, stale MCP anchors, recurring incident clusters without runbooks, active conflicts) plus 5-invariant `PromotionGate` diagnostics before approving skills.
  [Complete pedagogical & performance guide](https://github.com/devdownin/Kex-anHarness/blob/main/docs/GUIDE-COMPLET-AGENT.md).

## MCP from the browser

Under **Flux & intégrations** (**Intégrations** on 0.60.0 and earlier), connections can be tested before they are added,
enabled or disabled, restricted per tool, diagnosed, and imported/exported. HTTP, SSE and stdio
transports are supported. Each connection's **Details** panel exposes active/idle MCP sessions and
recent activity, and lets you call tools, browse/read resources and select resource templates;
template fields are generated immediately from the selected template instead of requiring a URI to
be assembled manually.

Runtime connections can be encrypted and persisted with `KEX_MCP_STORAGE_KEY`. For stdio servers,
executables remain opt-in through `KEX_MCP_STDIO_ALLOWED_COMMANDS`. MCP sessions expire after 30 minutes
of inactivity by default.

## A2A v1.0.1 multi-agent orchestration

Argos Supervisor supports the **Agent2Agent (A2A) v1.0.1** protocol (JSON-RPC 2.0 over HTTP + SSE)
with the same governance guarantees as MCP:

- **Agent Registry & governed discovery** (`/api/agent/a2a/agents`, `/discover`) — encrypted file store on `/var/lib/kex` or PostgreSQL under `shared-memory`, SSRF protection (`Redirect.NEVER`), dedicated circuit breakers (`a2a-agent-<id>`), anti-loop headers and explicit `ADMIN` approval (discovered peers always start `UNTRUSTED`).
- **Read-only A2A Server** (`KEX_A2A_SERVER_ENABLED=true`, off by default) — serves `GET /.well-known/agent-card.json`, `POST /api/agent/a2a/v1` and `POST /api/agent/a2a/v1/stream` (`message/send`, `message/stream`, `tasks/get`, `tasks/resubscribe`, `tasks/cancel`).
- **Durable delegations & missions** (`/api/agent/a2a/delegations`, `/api/agent/a2a/missions`, `/api/agent/a2a/missions/stream`) — tenant-isolated tracking with SHA-256 evidence hashes, `UntrustedText` wrapping and Micrometer metrics (`/api/agent/a2a/metrics`).
- Managed directly in the Control Center (**Agents A2A** in *Intégrations*, **Délégations A2A** in *Tâches*).
  [Full A2A architecture & configuration](https://github.com/devdownin/Kex-anHarness/blob/main/docs/A2A-ROADMAP.md).

## Multi-model routing, two-phase supervision & Flink SQL Assistant

- **Task-based Model Router (`kex.models.*`)** — routes `CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION` and `SUMMARIZATION` across multiple endpoints (Anthropic, OpenRouter, Ollama, vLLM, llama-server) with capability filtering, per-endpoint circuit breakers (`agent-model-<endpoint>`), deterministic Canary routing and asynchronous Shadow Mode A under an isolated budget.
- **Two-phase supervision (`KEX_AGENT_SUPERVISION_TWO_PHASE_REASONING=true`)** — splits MCP tool collection (`DIAGNOSTIC`) from structured JSON synthesis (`REASONING`) while keeping every anomaly anchored to verified tool calls.
- **Governed Flink SQL Assistant** — `POST /api/agent/kafka/sql/assist` (and the panel inside **Intégrations → Cluster Kafka**) validates candidate queries through a bounded read-only MCP loop (`VALIDATE`/`EXPLAIN`), never auto-executing anything.
  [Full Model Routing roadmap & local evals](https://github.com/devdownin/Kex-anHarness/blob/main/docs/MODEL-ROUTING-ROADMAP.md).

## A second MCP server: Argos RAG

[Argos RAG](https://github.com/devdownin/SpectraLLM) (images `spectrallm`) 0.10.0+ serves its indexed documentation over
MCP. Point the agent at it as well as at Argos Explorer, and one question can trace a record
through the cluster, then find the runbook that explains it:

```bash
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... -e KEX_AGENT_API_KEY=secret \
  -e KAFKA_EXPLORER_URL=http://host.docker.internal:8080 \
  -e SPECTRALLM_URL=http://host.docker.internal:8089 -e SPECTRA_API_KEY=... \
  -e SPRING_AI_MCP_CLIENT_STREAMABLEHTTP_CONNECTIONS_SPECTRALLM_URL=http://host.docker.internal:8089 \
  -e SPRING_AI_MCP_CLIENT_STREAMABLEHTTP_CONNECTIONS_SPECTRALLM_ENDPOINT=/mcp \
  compagnonsdudev/kex-agent-ai:latest
```

The key travels in `X-API-Key`, and only to requests under `SPECTRALLM_URL`. The agent keeps
`spectra_search`, `spectra_list_documents` and `spectra_preview_document`; `spectra_ask`, which would
have Argos RAG's own model write the answer, and the diagnostic `spectra_status` are denied by
default (`KEX_SPECTRA_ASK_DENIED=false` / `KEX_SPECTRA_STATUS_DENIED=false` to restore them).
[The full guide](https://github.com/devdownin/Kex-anHarness/blob/main/docs/MCP.md#spectrallm).

## Kafka operational reviews

On an agent image built after this feature is released, and with a compatible Argos Explorer MCP server connected, the agent can answer (check its advertised tools):

| Ask | MCP evidence | Interpretation |
|---|---|---|
| "Is the orders topic compliant in prod?" | `kex_topic_policy_review(topic, environment)` | Compares the observed settings with an **operator-configured** rule for that environment; `NOT_CONFIGURED` is not a pass. |
| "Is this consumer falling behind?" | `kex_consumer_lag_trend(topic, groupId)` | Needs two complete readings; the first or an expired baseline has no measured trend. |
| "Where does orders.dlq lead?" | `kex_dlq_review(queueTopic)` | Reads bounded Kafka evidence and reports the **declared** source, retry topics, monitoring reference and replay runbook. No automatic replay. |

| "Does the cluster match what the code declares?" | `kafka_topology_crosscheck(repository)` (local, opt-in) | Crosses the topics and groups Argos Architect reads in the repository with those Explorer lists, per service. Undeclared groups and topics not found are **candidates**; DLQs and partial reads are never reported as absent. `audit_output_dir` files them into the Argos Architect audit for human review. |

Configure topic policies and DLQ routes on **Argos Explorer**, not on the agent.
For a baseline that survives Explorer restarts or works across replicas, configure its
shared lag history directory on a writable volume with interprocess locking.
See [Argos Explorer's deployment example](https://github.com/devdownin/Kafkaexplorer/blob/main/docs/DOCKERHUB.md#operational-mcp-reviews)
and [the agent's MCP guide](https://github.com/devdownin/Kex-anHarness/blob/main/docs/MCP.md).
The agent distinguishes declarations from live observations and treats unavailable data
as unmeasured.

## Configuration

| Variable | Role |
|---|---|
| `KEX_AGENT_API_KEY` | Bearer for the agent's own API. **Without it every `/api/**` route answers `503`** — the agent refuses to serve rather than serve unauthenticated |
| `ANTHROPIC_API_KEY` | Model provider key. Absent, the agent starts and reports itself `DEGRADED` rather than pretending to be healthy |
| `KAFKA_EXPLORER_URL` | Base URL of the Argos Explorer MCP server |
| `EXPLORER_MCP_AUTH_TOKEN` | Bearer for that MCP server, when it requires one |
| `KEX_AGENT_LLM_PROVIDER` | `anthropic` (default) or `openai` — the latter also covers OpenRouter-compatible gateways |
| `KEX_MCP_STORAGE_KEY` | Encrypt and persist MCP connections created from the Control Center |
| `KEX_MCP_STDIO_ALLOWED_COMMANDS` | Explicit allowlist of executables accepted for stdio MCP servers |
| `SPECTRALLM_URL`, `SPECTRA_API_KEY` | Argos RAG's API and key, sent as `X-API-Key` to that URL only — see above |
| `KEX_AGENT_TASKS_ENABLED` | `true` turns on durable tasks (plan, approval, execution). Off, the **Tâches** screen says so and names this variable |
| `KEX_AGENT_AMIS_ENABLED` | `true` activates AMIS v3.0 multi-Prometheus/Alertmanager monitoring (`/api/v1/monitoring/**`, `/api/v1/ingestion/**` and **Supervision AMIS** UI) |
| `KEX_AGENT_AMIS_ENCRYPTION_KEY` | 32-byte Base64 AES-256 key required only for AMIS sources using `ENCRYPTED_RAW` payload storage |
| `KEX_AGENT_AMIS_INTAKE_AUTO_RUN` | `true` lets the AMIS → `AlertIntake` bridge auto-start investigation loops on `ALERT_FIRING` (off by default) |
| `KEX_AGENT_HARNESS_DELTA_ENABLED` | `true` activates SHA-256 durable-context session deduplication (`--delta`, >60% multi-turn character reduction) |
| `KEX_A2A_SERVER_ENABLED` | `true` exposes the read-only A2A v1.0.1 Agent Card and JSON-RPC/SSE endpoints (off by default). Set `KEX_A2A_SERVER_PUBLIC_BASE_URL` explicitly |
| `KEX_MODELS_ENABLED` | `true` activates task-based multi-model routing (`kex.models.*`), Canary and Shadow Mode A |
| `KEX_AGENT_SUPERVISION_TWO_PHASE_REASONING` | `true` splits supervision into Phase 1 MCP collection (`DIAGNOSTIC`) and Phase 2 JSON synthesis (`REASONING`) |

An unreachable MCP server never blocks startup: the agent boots, says so, and keeps serving what it
still can. [Every setting, with its reasons](https://github.com/devdownin/Kex-anHarness/blob/main/docs/CONFIGURATION.md).

## Health and observability

| Endpoint | Content |
|---|---|
| `/actuator/health` | Liveness and readiness — the only route left open, deliberately |
| `/actuator/prometheus` | Metrics (`gen_ai_*`, `kex_*`, `argos_amis_*`, Resilience4j circuit breakers), bearer required |
| `/api/v1/monitoring/health` | AMIS summary (source health, open quarantine, rejections, outbox lag), when AMIS is enabled |
| `/swagger-ui.html` | The API, documented from the running instance |

The container exposes `8081` and runs as an unprivileged user (`10001:10001`).

## Persistence

`/var/lib/kex` holds everything the agent remembers outside a database: long-term facts, skills a
human approved, the operating charter, and the encrypted MCP connections created from the console.
It is declared as a volume — mount a named one over it, or those survive only as long as the
container does:

```bash
docker run --rm -p 8081:8081 -v kex_state:/var/lib/kex ... compagnonsdudev/kex-agent-ai:latest
```

With the `shared-memory` profile and a PostgreSQL datasource, memory (`V22` bi-temporal), skills, the supervision audit,
decision state and the full AMIS v3.0 store (`V23`–`V24`: sources, alerts, DSL parsers, sharded outbox and replay jobs) move to the database instead — which is what you want behind a load
balancer, where a decision approved on one replica has to exist for the others. The encrypted MCP
connections stay on disk either way, so the volume is never pointless.

## What it will not do

The Argos Explorer MCP server is **read-only by default**. In front
of it the agent observes and recommends; it does not act. Where a capability can act, autonomy is
declared per capability, an execution mode can only narrow it, and anything below the confidence
floor goes back to a human. Nothing here is a default you inherit by accident: an unlisted capability
is forbidden. A declared risk level narrows it further: `N2` always waits for a person, `N3` never
runs through the agent.

<!-- ecosystem:start -->
### Quick-Launch Docker Hub Stack

Three `compagnonsdudev` MCP images wired together (part of the 6-app [ARGOS suite](https://github.com/devdownin/Argos)):

| Project | What it does | Image | License |
|---|---|---|---|
| [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) | Explore Kafka, query it in Flink SQL, audit it with AI — and serve it to agents as a read-only MCP server | [`compagnonsdudev/kafkaexplorer`](https://hub.docker.com/r/compagnonsdudev/kafkaexplorer) | AGPL-3.0-or-later |
| [Argos RAG](https://github.com/devdownin/SpectraLLM) | Turn your documents into a private, fine-tuned AI — local RAG, fine-tuning, and an MCP server over the corpus | [`compagnonsdudev/spectrallm`](https://hub.docker.com/r/compagnonsdudev/spectrallm) | AGPL-3.0-or-later |
| **Argos Supervisor** *(this project)* | A governed AI agent that works through MCP tools — supervision, human approvals, audit trail | [`compagnonsdudev/kex-agent-ai`](https://hub.docker.com/r/compagnonsdudev/kex-agent-ai) | GPL-3.0-or-later |

Supervisor reads Kafka via Explorer's MCP and searches docs via RAG's; Explorer can use RAG as its private LLM.

**Launch all three from published images** (no build):

```bash
git clone https://github.com/devdownin/Kafkaexplorer.git && cd Kafkaexplorer
docker compose -f compose/spectra-hub.yml -f compose/spectra-hub.mcp.yml \
  -f compose/ecosystem.yml up -d
```

Ports: **8080** Explorer · **8081** Supervisor · **8088**/**8089** RAG UI/API (`SPECTRA_UI_PORT=8088 SPECTRA_API_PORT=8089`) · **9092** Kafka. Full 6-app stack: [Argos Portal](https://github.com/devdownin/Argos).
<!-- ecosystem:end -->

## Project name

The project is now called **Argos Supervisor**. The
[GitHub repository](https://github.com/devdownin/Kex-anHarness) uses the new name. Published images
keep their existing `kex-agent-ai` names; deployment commands above continue to use those image names.
