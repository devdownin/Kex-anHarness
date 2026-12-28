<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="site/img/brand/supervisor-dark.svg">
  <img src="site/img/brand/supervisor.svg" alt="" width="96">
</picture>

# Argos Supervisor

### Stop asking AI to guess. Give it real tools.

**A production-minded AI agent built with Java 21, Spring Boot 4, Spring AI 2, MCP and A2A v1.0.1.**

[![CI](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/ci.yml)
[![CodeQL](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml/badge.svg)](https://github.com/devdownin/Kex-anHarness/actions/workflows/codeql.yml)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/devdownin/Kex-anHarness/badge)](https://scorecard.dev/viewer/?uri=github.com/devdownin/Kex-anHarness)
[![Java 21](https://img.shields.io/badge/Java-21-orange)](pom.xml)
[![Spring Boot 4.2](https://img.shields.io/badge/Spring_Boot-4.2-6DB33F?logo=springboot&logoColor=white)](pom.xml)
[![Spring AI 2.1](https://img.shields.io/badge/Spring_AI-2.1-6DB33F)](pom.xml)
[![MCP](https://img.shields.io/badge/MCP-stdio_·_SSE_·_streamable--HTTP-5A45FF)](docs/MCP.md)
[![A2A](https://img.shields.io/badge/A2A-v1.0.1_JSON--RPC_%2B_SSE-0EA5E9)](docs/A2A-ROADMAP.md)
[![Docker Hub](https://img.shields.io/docker/v/compagnonsdudev/kex-agent-ai?logo=docker&logoColor=white&label=Docker%20Hub&sort=semver)](https://hub.docker.com/r/compagnonsdudev/kex-agent-ai)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

[Website](https://devdownin.github.io/Kex-anHarness/) · [Why Argos Supervisor](#-why-argos-supervisor) · [Highlights](#-highlights) · [Quick start](#-quick-start) · [What you can ask it](#-what-you-can-ask-it) · [The Control Center](#-the-control-center) · [Docs](#-documentation) · [Ecosystem](#-ecosystem) · [🇫🇷 Français](README.fr.md)

</div>

---

> **Argos Supervisor is the new name of Kex.** It is part of the [Argos suite](#-the-argos-suite)
> (code `AS-SUP`). Only the displayed name changes: the
> [devdownin/Kex-anHarness](https://github.com/devdownin/Kex-anHarness) repository, the `kex-agent-ai` images, the Maven artifacts and
> the `kex.*` / `KEX_*` configuration keys keep their identifiers.

## A governed general-purpose agent

Argos Supervisor uses Kafka as a strong reference integration, but the agent is general-purpose: MCP can connect files, GitHub, SQL and business systems. Its differentiator is governance—capability autonomy, confidence thresholds, human approvals and an audit trail. Long-term summaries, reviewed reusable skills (scoped, indexed, with a contrastive replay before review), Slack/Teams/e-mail notifications, scheduled read-only tasks, local Ollama/vLLM routing, an Argos Supervisor MCP server, curated MCP installation and optional per-task stdio container isolation are documented in [Governed general-purpose agent](docs/GOVERNED-GENERAL-AGENT.md).

## ✨ Why Argos Supervisor?

Most AI agent demos generate plausible answers from model memory.

**Argos Supervisor goes and checks.**

Argos Supervisor connects language models to real systems through the
[Model Context Protocol (MCP)](https://modelcontextprotocol.io). It discovers tools at runtime,
invokes them securely, explains its decisions, and keeps humans in control through a complete
operations console.

A question like *"which topics received nothing today?"* becomes a real query against a real
cluster — not a confident-sounding guess. Every capability is explicit, every sensitive action is
controlled, and every result can be traced.

## 🚀 Highlights

- **Runtime MCP management** — add and test HTTP, SSE or stdio servers directly from the UI.
- **MCP 2025-11-25 and 2026-07-28** — per-connection protocol (`protocol: MODERN` for the stateless 2026-07-28), and the same two protocols on Argos Supervisor's own MCP server; tools keep their names across both ([docs/MCP.md](docs/MCP.md#connexions-mcp-2026-07-28)).
- **A2A v1.0.1 multi-agent protocol** — governed Agent Registry, SSRF & anti-loop guards, read-only A2A Server (`/.well-known/agent-card.json`, JSON-RPC + SSE), durable delegations and sequential/parallel MCP + A2A mission orchestration.
- **MCP sessions & Playground** — inspect session activity and lifecycle, browse resources and resource templates, and exercise MCP capabilities from the console.
- **Secure by default** — bearer authentication, encrypted MCP configuration and explicit stdio
  allowlists.
- **Per-tool permissions** — decide exactly which tools each connection may expose to the model.
- **Human-in-the-loop supervision** — approve, reject or automate actions by capability.
- **Built-in Control Center** — observe, understand, decide, act and verify from one interface.
- **Operational diagnostics** — health history, latency, connection tests and live tool refresh.
- **Portable configuration** — import and export MCP connections without exposing their secrets.
- **Multiple model providers & task-based routing** — Anthropic, OpenAI, Google Gemini, Mistral AI, OpenRouter, local OpenAI-compatible runtimes (Ollama, vLLM, llama-server) and multi-model routing (`kex.models.*`) across 8 task profiles (`CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION`, `SUMMARIZATION`), with pre-call capability filtering, per-endpoint circuit breakers, deterministic Canary and asynchronous Shadow Mode A under an isolated budget.
- **Governed Flink SQL Assistant & two-phase supervision** — read-only Flink SQL generation and bounded MCP validation (`POST /api/agent/kafka/sql/assist`, never auto-executed) in the console, plus optional two-phase supervision splitting MCP tool collection (`DIAGNOSTIC`) from structured JSON synthesis (`REASONING`).
- **Application monitoring integration (AMIS v3.0, opt-in)** — multi-Prometheus Pull (`PromqlGuard`, per-source circuit breakers & Virtual-Thread ENF batching), Alertmanager/generic Push (opaque endpoints, dual-key rotation, HMAC-SHA256), Push/Pull reconciliation, RE2/J declarative DSL with four-eyes & Shadow mode, sharded Outbox, `AlertIntake` bridge and `DRAFT` mapping proposer.
- **Kafka ready** — inspect topics, trace business keys, diagnose lag and query live data.
- **Docker ready** — run the agent alone or start the complete Kafka stack in one command.

## 🟠 Kafka ready out of the box

The optional [Autoroutes MCP integration](docs/AUTOROUTES.md) lets the agent turn verified audit
and event evidence into toll-station anomaly reports, preserving its existing source state and
verifying propagation. It requires an explicit station mapping and authorized write tools.

It ships wired to [Argos Explorer](https://github.com/devdownin/Kafkaexplorer), whose MCP server
exposes some forty-five tools over Kafka: topic listing, Flink SQL, schema inference, cross-topic key
tracing, cluster audits, process health, topic activity, consumer diagnosis, flow health,
before/after verification, incident evidence, catch-up estimates, pending business keys, consumer
progress, cluster health and recent changes. They are read-only by default; the few write tools, such
as the approval-gated DLQ replay, exist only once an operator lifts read-only. The model chooses the appropriate tool; the MCP server enforces the
operational guardrails. One `docker compose up` and you are asking questions of your broker in
plain language — while retaining an audit trail of what the agent actually did.

## ⚡ Quick start

```bash
export ANTHROPIC_API_KEY=sk-ant-...
export EXPLORER_MCP_AUTH_TOKEN="$(openssl rand -hex 32)"
export KEX_AGENT_API_KEY="$(openssl rand -hex 32)"

docker compose up -d
```

Prefer another hosted vendor? Same command — swap `KEX_AGENT_LLM_PROVIDER` and the provider key
(or activate the matching Spring profile `openrouter`, `openai`, `gemini`, `mistral`):

```bash
# OpenRouter (gateway — one key, many models)
export KEX_AGENT_LLM_PROVIDER=openrouter OPENROUTER_API_KEY=sk-or-v1-...

# OpenAI (direct)
export KEX_AGENT_LLM_PROVIDER=openai     OPENAI_API_KEY=sk-...

# Google Gemini (direct)
export KEX_AGENT_LLM_PROVIDER=gemini     GEMINI_API_KEY=AIza...

# Mistral AI (direct)
export KEX_AGENT_LLM_PROVIDER=mistral    MISTRAL_API_KEY=...
```

See [Choosing the model provider](docs/CONFIGURATION.md#choisir-le-fournisseur-de-modele) for model
defaults, multi-provider routing (`kex.models.*`), local runtimes and privacy trade-offs.

Just the agent, against an Explorer you already run:

```bash
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... -e KEX_AGENT_API_KEY=secret \
  -e KAFKA_EXPLORER_URL=http://host.docker.internal:8080 \
  compagnonsdudev/kex-agent-ai:latest
```

Three containers: a Kafka 4.3 broker (KRaft), Argos Explorer with its MCP server switched on,
and this agent wired to it. Explorer lands on **http://localhost:8080**, the agent on
**http://localhost:8081**.

```bash
curl -X POST localhost:8081/api/agent/chat \
  -H "Authorization: Bearer $KEX_AGENT_API_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"message":"List the topics whose name starts with demo. and tell me which ones are empty."}'
```

```json
{"conversationId":"3f2b…","content":"Eight topics match demo.*. Three are empty: demo.returns, …"}
```

Or open **http://localhost:8081** for the **Control Center** — the console the agent serves itself.
Paste the same bearer once; it lives in `sessionStorage` and never leaves the browser.

No Docker? [Run it from source](docs/CONFIGURATION.md#lancer-depuis-les-sources) — JDK 21 and `./mvnw spring-boot:run`.

## 🧭 The Control Center

The agent ships with its own operations console at `/`, built around one loop:
**observe → understand → decide → act → verify.**

The console's screens are in French. The navigation has three groups — supervision first, the
chat reachable but never the home screen. In navigation order:

| Screen | What it answers |
|---|---|
| **Centre d'opérations** (Operations center) | Summary, triage and anticipation: overall state, investigations by state, what needs me, predicted breaches, what is still missing to get started — folded to one line while an anomaly or an approval is waiting; disabled modules gathered on one *Not enabled here* line |
| **Applications & services** | Per-process state, delay, coverage and trend, with saved views; declared services and their direct dependencies, each marked declared or observed |
| **Flux & intégrations** (Flows & integrations) | Three tabs: Kafka flows, MCP connections and A2A agents. Kafka cluster first: a topic opens as the chain producers → topic → consumer groups → downstream services, a dead-letter topic is diagnosed against a source you pick; then MCP connections (add, test, restrict per tool, diagnose, import/export, invoke), governed A2A v1.0.1 peer agents, the recommended catalogue and governed Flink SQL Assistant |
| **Supervision AMIS** *(opt-in)* | Lazy-loaded five-tab workspace for AMIS v3.0: multi-Prometheus/Alertmanager sources & dual-key secret rotation, canonical alerts & Push/Pull reconciliation, quarantine/unknown formats with two-step Replay (`DRY_RUN` → `APPLY`) and `DRAFT` mapping proposer, RE2/J DSL parser workshop with four-eyes promotion & Shadow reports, and guided PromQL console (`PromqlGuard`) |
| **Incidents & anomalies** | Two tabs. *Incidents*: symptoms, evidence, decisions and timeline on one screen; processes hit in the same cycle appear as a *correlated grouping* (*Regroupement corrélé*), never as an established incident. *Alertes*: grouped, deduplicated, each tied to a process, a recommendation and its grouping. Each shows the process's declared business context — criticality, today's deadline with the time left, impact — and, at equal severity, the most critical comes first |
| **Investigations** | Hypotheses with the harness-computed score against the confidence threshold, what keeps each one below it, every cited piece of evidence counted or set aside with the reason, the tool calls and the closed incidents they resemble — opt-in |
| **Prévisions** (Forecasts) | TimesFM forecasts read from Argos Explorer, with their measured quality and the model's error against simple methods |
| **Agent & MCP** | Mode, per-capability autonomy and floors with each capability's declared N0–N3 risk level and the autonomy it actually leaves, performance, notifications, governance, automations |
| **Décisions & approbations** | Every decision, its observations, its confidence, its N0–N3 risk level, and what it actually did; where you approve, the exact parameters sent and what approving triggers, in plain words |
| **Tâches** (Tasks) | Durable plans: proposal, approval, execution, measured success — opt-in |
| **Conversation** | The chat, streamed, with the tools it ran and the resolved model route |
| **Activité** (Activity) | Alerts, decisions, actions and state changes in a single timeline, under an hourly chart by type |
| **Connaissance** (Knowledge) | Long-term memory, durable summaries, knowledge base |
| **Système** (System) | Instance health, tokens consumed, HTTP requests, JVM memory |
| **Audit** | Actor, action, reason, policy version, result, correlation id |
| **Paramètres** (Settings) | Console preferences, resolved model, multi-model routes (Canary & Shadow Mode A), detection thresholds, monitoring, Argos Supervisor MCP server |

The former **À traiter** queue is still served at `#/attention`, as the triage queue of the
Operations center. The period (`15m` to `7d`) and process filters travel in the address
(`periode`, `perimetre`), so a shared link reopens the same filtered view. A non-modal **context
panel** anchors the current view (screen · process · period) and offers read-only shortcuts only.
Auto-refresh pauses while a table is hovered or focused, and starts off under the system's reduced
motion setting.

**On a fresh install**, the Overview opens with a setup checklist — API token, model key, a
*reachable* MCP server, declared processes, the first cycle, Kafka — and says, step by step, what is
missing. **Exécuter maintenant** (*Run now*) stays disabled, its reason in the tooltip, until a cycle
can actually succeed, and an empty page's button leads to whatever lifts the blocker rather than
promising an analysis it cannot run. The process and period filters appear only on the screens they
filter, and default to the last 24 hours.

A few things it deliberately does:

- **An analysis cycle runs on request by default, and off a schedule only where it can be locked.**
  A bare scheduler would have every replica launch its own cycle in multi-instance, firing every
  action twice. `kex.agent.supervision.schedule.enabled` turns on an unattended cycle behind a
  shared lock, but only under the `shared-memory` profile — the only place that lock can live.
- **Nothing is invented to fill the screen.** No process declared means an empty dashboard, and a
  measurement the tools could not produce is `UNKNOWN`, never `OK`. A state that looks healthy
  because the data is missing is exactly what makes an outage go unnoticed.
- **Autonomy is set per capability, and the mode can only narrow it.** A capability not named in
  the policy is forbidden — the right to act is not inherited from an install.
- **Each capability can demand more confidence than the global floor, never less.** Restarting a
  consumer deserves more certainty than sending a notification. A per-capability floor can only
  raise the global one: letting it lower the floor would quietly weaken the guarantee the global
  setting is there to carry, and nobody could read a policy without checking every line.
- **Confidence never travels alone.** It is always shown next to the observations it rests on,
  because a percentage produced by a model is not a measured probability.
- **A partial read proves presence, never absence.** MCP tools that carry a `coverage` envelope
  say what they did *not* read; an `OK` returned on an explicitly incomplete pass becomes `UNKNOWN`,
  while a `WARNING` or `ERROR` stands — what was seen was seen.
- **The same symptom twice is one alert, not two.** Alerts are deduplicated across cycles and carry
  how often they recurred; one the latest cycle no longer sees has stopped being true and leaves.
- **The agent measures itself, without inventing figures.** Its relevance rate counts only the
  recommendations a human ruled on — an autonomous run never confirms itself — and stays absent
  until someone has ruled, where a `0` would read as "always wrong".
- **Colour never carries a state by itself.** Every state ships a glyph and a label too.
- **A switched-off feature is not an outage.** Tasks, the knowledge base or the Argos Supervisor MCP server,
  when disabled, say which variable turns them on — not "unknown resource" under a *Retry* button.
- **An empty page says why it is empty** — nothing analysed yet, a filter that excludes everything
  (named, and removable in one click), or genuinely nothing.
- **Sensitive actions confirm with what they will do** — *Confirm: restart Consumer Integration-02*,
  not *Are you sure?*

## 💬 What you can ask it

With Argos Explorer connected, the model has real verbs instead of vague recall:

| You ask | The agent calls | You get |
|---|---|---|
| *"What's in demo.orders?"* | `kex_preview_messages`, `kex_infer_schema` | Real records, plus the structure inferred from them |
| *"Where did order ORD-1042 go?"* | `kex_trace_key` | Its path across topics, hop by hop, with latency |
| *"Why is the DLQ filling up?"* | `kex_run_audit`, `kex_get_audit` | A graded diagnosis, not a metadata dump |
| *"Which consumer groups are behind?"* | `kex_diagnose_consumer` / `kex_consumer_lag` | A measured verdict plus lag and backlog age |
| *"Has orders fallen behind since the last check?"* | `kex_consumer_lag_trend` | Change and rates from two complete readings; an unavailable baseline is reported as unmeasured |
| *"Does orders meet our prod topic rules?"* | `kex_topic_policy_review` | Each configured threshold checked against observed configuration, or `NOT_CONFIGURED` |
| *"Will billing catch up before 18:00?"* | `kex_catch_up_estimate`, `kex_pending_business_keys` | Projected catch-up instant at measured rates, and how many business keys wait — or why there is no estimate |
| *"Is the cluster itself at fault? What changed?"* | `kex_cluster_health`, `kex_recent_changes` | Offline / under-replicated partitions and missing brokers; config, partition, offset-reset and membership changes since the last reading |
| *"How do we handle orders.dlq?"* | `kex_dlq_review` | Bounded Kafka evidence alongside declared source, retries, monitoring and replay runbook |
| *"Is this integration process healthy?"* | `kex_process_health`, then `kex_incident_evidence` if needed | Process status with evidence and coverage |
| *"Where does this flow lose events?"* | `kex_flow_health` | The largest measured stage-to-stage drop, without claiming causality |
| *"Count yesterday's orders over 100 €"* | `kex_sql_query` | The Flink SQL it ran, and the rows it got back |

The model picks the tool; the server enforces the guardrails. Explorer is read-only by default, with
a deny-list, rate limiting and an audit trail — **the agent inherits those, it does not replace them.**

More prompts — durable memory across conversations, structured output, how a reusable skill is born,
and the refusals that are the real demo — are in [`docs/EXEMPLES.md`](docs/EXEMPLES.md), together
with the capabilities that are *not* prompts at all.

## 🧭 The Argos suite

Argos Supervisor is one of the six applications of the [Argos suite](https://devdownin.github.io/Argos/), whose goal is to check that what runs in production is what the architecture said would run. Each application also works on its own. See the [project overview (French)](https://github.com/devdownin/Argos/blob/main/argos.md).

| Application | Code | Role in the suite | Links |
|---|---|---|---|
| Argos Portal | `AS-PTL` | **Entry point.** Presents the suite, hosts shared contracts and starts it as one stack | [website](https://devdownin.github.io/Argos/) · [repository](https://github.com/devdownin/Argos) |
| Argos Explorer | `AS-EXP` | **Observation.** Explores Kafka, measures flows and serves them to agents, read-only | [website](https://devdownin.github.io/Kafkaexplorer/) · [repository](https://github.com/devdownin/Kafkaexplorer) |
| **Argos Supervisor** *(this one)* | `AS-SUP` | **Supervision.** Turns the design into the monitoring it needs, and acts under human approval | [website](https://devdownin.github.io/Kex-anHarness/) · [repository](https://github.com/devdownin/Kex-anHarness) |
| Argos Architect | `AS-ARC` | **Design.** Documents and audits the architecture from the code, and exports the supervision manifest | [website](https://devdownin.github.io/myarchitect/) · [repository](https://github.com/devdownin/myarchitect) |
| Argos RAG | `AS-RAG` | **Knowledge.** Private local RAG with cited sources, QLoRA/DPO fine-tuning, read-only MCP and governed OpenAI gateway | [website](https://devdownin.github.io/SpectraLLM/) · [repository](https://github.com/devdownin/SpectraLLM) |
| Argos Pocket | `AS-PKT` | **Mobile SRE cockpit.** Native Android 15+ client for Argos Supervisor (REST & A2A v1.0) | [website](https://devdownin.github.io/kex-pocket/) · [repository](https://github.com/devdownin/kex-pocket) |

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

## 🔌 Plug in your own MCP server

Three transports, no code:

```yaml
spring:
  ai:
    mcp:
      client:
        stdio:                       # a local process
          connections:
            filesystem:
              command: npx
              args: ["-y", "@modelcontextprotocol/server-filesystem", "/data"]
        streamable-http:             # a remote server
          connections:
            my-tools:
              url: https://mcp.internal.example.com
              endpoint: /mcp

kex:
  mcp:
    bearer-tokens:                   # if it needs authentication
      - url-prefix: https://mcp.internal.example.com
        token: ${MY_MCP_TOKEN}
```

Restart, then `GET /api/agent/mcp/servers` tells you what it found. The whole story — including what
MCP is, if this is your first one — is in [`docs/MCP.md`](docs/MCP.md).

You can also manage them under **Intégrations** in the console: test before add, HTTP or stdio,
per-tool permissions, diagnostics, enable/disable and import/export. Each connection's **Details**
panel exposes active/idle sessions and their activity, and lets you call tools, read resources and
fill resource templates. Resource-template fields are generated as soon as a template is selected, so parameterized
resources can be exercised without hand-building their URI. Sessions are tracked in a registry and
expire after 30 minutes of inactivity by default.

Set `KEX_MCP_STORAGE_KEY` to encrypt and retain these connections; for stdio, explicitly allow
executables with `KEX_MCP_STDIO_ALLOWED_COMMANDS=npx,uvx`.

### Worked example: a second server, SpectraLLM

[SpectraLLM](https://github.com/devdownin/SpectraLLM) (0.10.0+) serves a read-only MCP server over
its indexed document corpus. Pointing the agent at it as well as at Argos Explorer lets one
question cross both: trace a record through the cluster with `kex_*`, then look up the runbook that
explains it with `spectra_search`.

The agent keeps `spectra_search`, `spectra_list_documents` and `spectra_preview_document`.
`spectra_ask` is denied by default — it would have SpectraLLM's own model write the answer: two
models in series, twice the cost, and sources the agent no longer controls. `spectra_status` is a
diagnostic for operators. Both come back with `KEX_SPECTRA_ASK_DENIED=false` /
`KEX_SPECTRA_STATUS_DENIED=false`. What belongs in SpectraLLM and what belongs in the agent's own
knowledge base — rights, freshness, provenance — is in [`docs/CONNAISSANCE.md`](docs/CONNAISSANCE.md#et-spectrallm-).

```bash
SPECTRALLM_URL=http://host.docker.internal:8089 SPECTRA_API_KEY=… \
  docker compose -f docker-compose.yml -f compose/spectrallm.yml up -d
```

Two things this example teaches about any server: the credential is not always a bearer token
(SpectraLLM reads `X-API-Key`, hence `header: X-API-Key` on its `kex.mcp.bearer-tokens` entry),
and a connection is added by the overlay rather than by default, because a declared server that is
not running would make the agent report it as down. Details in
[`docs/MCP.md`](docs/MCP.md#spectrallm).

### Built-in companion server: Argos Architect (`kex://skills` + MCP)

[Argos Architect](https://github.com/devdownin/myarchitect) is declared by default under the `myarchitec`
MCP connection (`MYARCHITEC_MCP_URL`, defaulting to `http://localhost:8090/mcp`, and bundled in
[`docker-compose.yml`](docker-compose.yml) as `myarchitec-mcp` on port **8090**). It adds software
architecture auditing, `tree-sitter` AST analysis, dependency/debt detection and functional/technical
specification discovery, and exposes 14 governed Agent Skills via `kex://skills` +
`skill://{name}/SKILL.md` for one-click import into human review. External analysis tools
(`run_static_analysis`, `run_architecture_rules`) and human decisions (`set_human_review`,
`apply_human_review`, `apply_batch_review`, `review_dat_decision`, `manage_dat_mapping`) stay
`governed-only: true` by default. Details in [`docs/MCP.md`](docs/MCP.md#argos-architect).

**Code × cluster cross-check** (opt-in, `kex.agent.kafka.topology-crosscheck.enabled`): the local
tool `kafka_topology_crosscheck` reads the Kafka topics and groups a repository declares (Argos Architect)
and the ones the cluster holds (Explorer), then sorts them per service: declared and present,
declared but not found, present but not found in the code read. Dead-letter queues and a partial
read never pass for an absence. With `audit_output_dir`, the result is filed into Argos Architect's audit
as candidates awaiting human review, with their review sheet. A repository subfolder is read alone.
Details in [`docs/A2UI-ROADMAP.md`](docs/A2UI-ROADMAP.md#topologie-déclarée-et-topologie-observée).

## 🔭 API

| Method | Route | What it does |
|---|---|---|
| `POST` | `/api/agent/chat` | Ask a question, get an answer, the `conversationId`, the tools it used, the tokens it cost and why the model stopped |
| `POST` | `/api/agent/chat/structured` | Same, answered as JSON matching a schema you supply |
| `POST` | `/api/agent/chat/stream` | Same, streamed as named SSE events: `conversation`, `token`, `tool`, `error` |
| `DELETE` | `/api/agent/conversations/{id}` | Forget a conversation |
| `GET` | `/api/agent/mcp/servers` | Which MCP servers are connected, and what they expose |
| `POST` | `/api/agent/mcp/servers/{connection}/tools/{tool}` | Call a tool directly, no model involved |
| `GET` | `/api/agent/mcp/servers/{connection}/resources` | List a server's resources |
| `GET` | `/api/agent/mcp/servers/{connection}/resource?uri=…` | Read one |
| MCP session APIs | `/api/agent/mcp/**` | Track MCP session lifecycle and activity for the Control Center |
| `POST` `GET` `DELETE` | `/api/agent/knowledge` | Feed, search and prune the knowledge base (when enabled) |
| `GET` | `/api/agent/supervision/overview` | Everything the first screen needs, in one request |
| `POST` | `/api/agent/supervision/cycles` | Run an analysis cycle now |
| `GET` | `/api/agent/supervision/decisions` | Every decision, with its observations and outcome |
| `POST` | `/api/agent/supervision/decisions/{id}/approve` `…/reject` | Human-in-the-loop on a pending action |
| `GET` `PUT` | `/api/agent/supervision/policy` | Mode, per-capability autonomy and confidence floors, thresholds — versioned |
| `GET` | `/api/agent/supervision/risks` | The N0–N3 level declared for each capability; `null` when undeclared, never guessed |
| `POST` | `/api/agent/supervision/pause` `…/resume` | Stop and restart analysis |
| `GET` | `/api/agent/kafka/topics` | Topics, with unmeasured values shown as unmeasured, never as zero |
| `GET` | `/api/agent/kafka/topics/{topic}/lag` | The groups reading a topic, with the tool's own lag verdict |
| `GET` | `/api/agent/kafka/topics/{topic}/activity` `…/dlq?source=` | `kex_topic_activity` and `kex_dlq_diagnosis` relayed as-is with their coverage, never recomputed |
| `GET` | `/api/agent/investigations/{id}/ledger` | Confidence threshold, blockers per hypothesis, the fate of each cited piece of evidence and linked past incidents — recomputed by the harness |
| `GET` | `/api/agent/topology` `…/topics/{topic}` `…/services/{name}` | Declared topology and its observed side, each element with its origin (when investigations are enabled) |
| `POST` | `/api/agent/kafka/sql/assist` | Governed Flink SQL generation with bounded read-only MCP validation (never auto-executed) |
| `GET` | `/api/agent/llm` | Resolved model, multi-model routes, Canary & Shadow Mode A status, endpoint circuit breakers |
| `GET` | `/api/agent/supervision/alerts` | Deduplicated, prioritized, each carrying its pending action |
| `GET` | `/api/agent/supervision/performance` | How the agent itself is doing — relevance, autonomy, delays |
| `GET` | `/api/agent/supervision/audit` | Who did what, why, under which policy, with what result |
| `POST` | `/api/v1/ingestion/webhooks/{endpointId}` | AMIS opaque webhook ingestion (`202 Accepted`, Bearer/Basic or HMAC-SHA256 anti-replay, opt-in) |
| `GET` `POST` | `/api/v1/monitoring/sources` `…/alerts` `…/parsers` `…/replay-jobs` | AMIS v3.0 multi-Prometheus sources, guarded PromQL (`/query`), Push/Pull reconciliation, RE2/J DSL parsers (four-eyes), `DRAFT` mapping proposer (`/formats/unknown/{hash}/propose-mapping`) and ENF facade (`/requirements/evaluate`) |

The OpenAPI description is served at `/v3/api-docs`, with Swagger UI at `/swagger-ui.html`, and the
Control Center at `/`. All three are open on `GET`: the *shape* of the API is already public in this
repository, and the console is inert HTML that holds no secret — hiding either would only make them
unusable in a browser. What is protected is everything that acts or costs money.

Every route under `/api/**` requires `Authorization: Bearer $KEX_AGENT_API_KEY`. `/actuator/health`
stays open for container probes.

The stream emits a `tool` event each time one finishes — name, duration, whether it failed — so the
connection is never silent for the minute a tool may take, and a UI can show what the agent is doing.
The blocking route returns the same list in its `tools` field. The stream opens with a `conversation`
event carrying the id — a client that did not supply one can
still follow up and clean up — and a failure arrives as an `error` event rather than a socket that
simply stops, which a client cannot tell apart from a finished answer. Exchanges are capped at
`kex.agent.request-timeout` (120s by default), tool rounds included; the blocking route answers
`504` past it.

## 🔐 Security posture

- **Closed by default.** No `kex.agent.api-key` configured → `/api/**` answers `503`, not `200`.
  An agent that spends tokens and executes tools does not ship open.
- **Loopback by default.** Compose binds every port to `127.0.0.1`; `BIND_ADDR=0.0.0.0` is a decision
  you make, not one you inherit.
- **Tokens stay where they belong.** The MCP bearer is injected only on requests matching the
  declared URL prefix, so one server's credential never reaches another.
- **The direct tool endpoint has no model in the loop.** Authorization is entirely on the caller.
  Read [`docs/ARCHITECTURE.md#lendpoint-dappel-direct`](docs/ARCHITECTURE.md#lendpoint-dappel-direct)
  before exposing it.
- **The audit can name a person, not just a key.** Set
  `spring.security.oauth2.resourceserver.jwt.issuer-uri` and the agent accepts OIDC tokens
  alongside its API keys — the audit then records the username claim rather than an integration
  name. Roles come from a declared mapping, never from the token's own word for them. Without an
  issuer nothing changes: no decoder is declared, no JWT chain is wired.
- **Data isolation is a separate axis from identity.** Long-term memory, approved skills, the
  charter and automations belong to a *tenant*; the name is what the audit records. Undeclared, a
  key is its own tenant — existing installations find their data exactly where they left it.

## 📚 Documentation

| Document | What's in it |
|---|---|
| [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) | Components, request lifecycle, and the design decisions with their reasons |
| [`docs/MCP.md`](docs/MCP.md) | What MCP is, the three transports, connecting a server, writing your own |
| [`docs/CONFIGURATION.md`](docs/CONFIGURATION.md) | Every property and environment variable, the profiles, running from source |
| [`docs/OBSERVABILITE.md`](docs/OBSERVABILITE.md) | Cost and tool metrics, scraping them, what to alert on |
| [`docs/CONNAISSANCE.md`](docs/CONNAISSANCE.md) | The knowledge base: why it is off, how to turn it on, how to feed and debug it, and how it compares with SpectraLLM |
| [`docs/TOOL-CONTROLS.md`](docs/TOOL-CONTROLS.md) | Per-tool rules: denial, read-only retries, allowed argument values, destinations |
| [`docs/CARTE-OUTILS.md`](docs/CARTE-OUTILS.md) | Visual tool map (FR): the 4 tool families, 6-step governed pipeline, and question → tool matrix |
| [`docs/FORECAST-STACK.md`](docs/FORECAST-STACK.md) | The complete Kafka + Explorer + TimesFM stack, its diagnostic, and troubleshooting |
| [`docs/MODEL-ROUTING-ROADMAP.md`](docs/MODEL-ROUTING-ROADMAP.md) | Task-based multi-model routing (`kex.models`), Canary, Shadow Mode A, local evals and `KafkaExplorer` P4 gateway |
| [`docs/EVOLUTION-3-AIOPS-ROADMAP.md`](docs/EVOLUTION-3-AIOPS-ROADMAP.md) | Evolution 3 AIOps/SRE roadmap (FR): stateful investigations, hypotheses, PII scrubbing, N0–N3 risk matrix and `BENCH-SCN-001` |
| [`docs/ARGOS-SUPERVISION-AMIS.md`](docs/ARGOS-SUPERVISION-AMIS.md) | Application monitoring integration spec v3.0 (AMIS, FR): multi-Prometheus Pull, Alertmanager/generic Push, Push/Pull reconciliation, RLS, sharded Outbox, quarantine & async replay |
| [`docs/AGENT-EVALUATIONS.md`](docs/AGENT-EVALUATIONS.md) | Agentic & structured evaluation suites, `p50`/`p95` thresholds and regression gates |
| [`docs/USER-WORKSPACE.md`](docs/USER-WORKSPACE.md) | The `/app` user workspace: guided starters & missions, approvals, history and team skills |
| [`docs/EXEMPLES.md`](docs/EXEMPLES.md) | Example prompts per capability, what the agent refuses, and a five-minute demo |
| [`docs/GUIDE-COMPLET-AGENT.md`](docs/GUIDE-COMPLET-AGENT.md) | Pedagogical yet rigorous overview (FR): every capability, how to use it, what it improves, and honest limits |
| [`docs/guide/README.md`](docs/guide/README.md) | Beginner-friendly Word guide: roles, supervision cycle, 26 algorithms, gains and constraints |

## 🧪 Tests

```bash
./mvnw verify
```

The test suite runs without network access or secrets. It includes an MCP integration test that
stands up a **real** streamable-HTTP server behind a bearer token and drives the actual client
through handshake,
`tools/list`, `tools/call`, `resources/list` and `resources/read` — the transport is exercised, not
mocked.

CI additionally builds the Docker image and smoke-tests it — the container must start with **no MCP
server reachable at all**, refuse an unauthenticated call, and serve an authenticated one — then
brings a real compose stack up (`compose/smoke.yml`: the agent plus a stub MCP server) and checks
the agent discovers the stub, its tool, and calls it through the network with the shared bearer.

## 🗺️ Stack

| Component | Version |
|---|---|
| Java | 21 |
| Spring Boot | 4.2.0 |
| Spring AI | 2.1.0 |
| Model | Anthropic, OpenAI-compatible gateways (OpenRouter, Ollama, vLLM, llama-server) + task-based routing |
| MCP | `spring-ai-starter-mcp-client` — stdio, SSE, streamable-HTTP |

## 📖 Give it what your team knows

MCP tools say what **is** in the cluster. They do not say what your team **knows**: the topic naming
convention, the runbook for a filling DLQ, why `demo.orders` keeps 7 days. Turn the knowledge base
on and every question is searched against it first, with the relevant passages added to the prompt.

```bash
curl -X POST localhost:8081/api/agent/knowledge \
  -H "Authorization: Bearer $KEX_AGENT_API_KEY" -H 'Content-Type: application/json' \
  -d '[{"text":"demo.orders keeps 7 days — audit requirement, see ticket OPS-412.",
        "metadata":{"source":"runbook"}}]'
```

It ships **off**: retrieval needs an embedding model, which is infrastructure the agent does not
impose to start. [`docs/CONNAISSANCE.md`](docs/CONNAISSANCE.md) has the three ways to provide one,
and the `GET` route that runs the exact same search the model sees — so a disappointing answer is
diagnosed against the base, not guessed at.

## 🛡️ Supply chain

Every release image is built from a tagged commit and published for `linux/amd64` to Docker Hub
and GHCR with an SBOM, after a vulnerability scan of the very image about to be pushed. The build itself emits a CycloneDX SBOM (`target/classes/META-INF/sbom/`), CI enforces the
license headers, the format, and a coverage floor, CodeQL runs per pull request and weekly, OpenSSF
Scorecard weekly, and Dependabot watches Maven, Actions and Docker. Every GitHub Action is pinned by
commit SHA.

## 🤝 Contributing

[`CONTRIBUTING.md`](CONTRIBUTING.md) for the workflow and the house rules, [`SECURITY.md`](SECURITY.md)
for reporting a vulnerability — privately, never as an issue.

---

### Build agents that act — and stay accountable.

If you believe AI agents should use real tools, explain their decisions and remain under operational
control, **star the project and help shape what production-grade agentic AI should look like.**

## 📄 License

GPL-3.0-or-later — see [LICENSE](LICENSE).

## TimesFM forecasts

**Control Center → Forecasts** reads Argos Explorer’s persisted forecasts through five read-only MCP tools.
Choose an environment and an approved metric, inspect history, Q10/Q50/Q90, realised quality,
baseline scores and predicted threshold breaches, then prepare an agent conversation.
SHADOW, expired forecasts and fallback strategies remain explicit; no inference or activation runs in Argos Supervisor.
See the [integration and operator guide](docs/TIMESFM.md) for setup and scope limits.

The dashboard highlights upcoming risks. In-view help explains modes and quality scores,
resource links lead to topics, groups and processes, and optional refresh reads results every 60 s.
The process creation wizard offers an approved series and persists the explicit association
without restarting. Existing process details also support association management and show future
risks, forecast dates and realised quality; YAML remains an optional export. See the [prompt and wizard examples](docs/EXEMPLES.md#timesfm--démonstration-et-prompts-opérationnels).

## Reliability and durable tasks

- [Agent evaluations and regression thresholds](docs/AGENT-EVALUATIONS.md)
- [Independent action verification](docs/ACTION-VERIFICATION.md)
- [Durable plans, approvals and recovery](docs/DURABLE-TASKS.md)
- [Invocation policies and selective tool context](docs/TOOL-CONTROLS.md)

The Tasks console separates a proposed plan, approval, execution and measured success.
Unknown mutations are reconciled without replay. Tasks and selective tool discovery are opt-in.
After upgrading, declare real read-only tools with `kex.agent.tools.rules.<name>.read-only=true`
to retain transient MCP retries; unclassified tools are no longer automatically retried.

[Success evidence and shared budgets](docs/VERIFIED-LEARNING-BUDGETS.md) tell a finished answer apart from a verified objective. The [knowledge base](docs/CONNAISSANCE.md) applies rights, environment, freshness and dated provenance.

Tasks are off by default: the **Tâches** screen then says so and names the variable,
`KEX_AGENT_TASKS_ENABLED=true`.

## User workspace

Open `/app` for a simple interface. The **My work** home groups running requests, decisions and recent results, with freshness notices. Request tracking shows the last received activity and warns after a minute without new information; it does not infer a server failure. Results group the conclusion, dated sources, limits and next action. Approval screens explain the exact scope, possible effects and rollback limitations before the separate approval and launch decisions.

Available features: free-form requests, guided starters, approved team skills,
streamed progress, sources and recent requests. The expert Control Center stays at `/`.
Both interfaces link to each other. See [the user workspace guide](docs/USER-WORKSPACE.md)
for permissions, history scope and completion semantics.

Guided clarifications offer selectable answers; completed results separate observations, uncertainties and next actions. Skill forms display declared parameters, prerequisites and expected checks. Technical execution details remain expandable.

The user workspace also offers server-backed plans for OPERATOR/ADMIN review, with separate approval and launch confirmations. Account-scoped favorites persist on this browser; prepared relaunches recheck skills and create a new conversation only after sending.


Preferences in the notification center control alerts for results, clarification requests and pending approvals. Browser alerts require explicit permission and contain no request details. Notifications work while the page stays open.


The user workspace supports explicit process/period/environment context and previewed text attachments, an attention queue, completion summaries, private server history across devices, and searchable skills grouped by user need. Server history follows authenticated account/tenant/authority boundaries, uses atomic local files or the shared-memory JDBC store, and never resumes a prompt automatically.


First-time users see a dismissible startup guide explaining requests, results and approvals, with three examples drawn from available team skills and guided starters. Examples prepare the existing form without running it. The guide can be reopened and its dismissal is scoped to the account and tenant on this browser.

Guided missions (`/api/agent/workspace/missions`) also guide operators through profile-based checks with structured evidence sections and team badges.

## Complete TimesFM stack

Start Kafka, Argos Explorer, PostgreSQL, TimesFM and Argos Supervisor together:

```sh
bin/forecast-stack.sh
```

[Configuration et démarrage](docs/FORECAST-STACK.md).

## Context and diagnostic specialists

Optional paginated tool results, conversation compaction, read-only diagnostic specialists and progressive tool discovery extend the existing governed harness. Each feature is off by default and keeps tenant permissions and shared budgets. See [configuration and limits](docs/HARNESS-CONTEXT.md).

## A2A v1.0.1 multi-agent orchestration

Argos Supervisor implements the **Agent2Agent (A2A) v1.0.1** protocol (JSON-RPC 2.0 over HTTP + SSE) alongside MCP without relaxing any governance invariant:

- **Client & governed Agent Registry** (`/api/agent/a2a/agents`) — encrypted file store or PostgreSQL (`shared-memory`), explicit `ADMIN` approval bound to the destination (a card that moves its JSON-RPC URL goes back to pending), governed discovery (`/discover`, always `UNTRUSTED` until approved), SSRF protection (`Redirect.NEVER`, cloud metadata always blocked), bounded reads, dedicated circuit breaker (`a2a-agent-<id>`) and anti-loop headers.
- **Read-only A2A v1.0 Server** (`kex.a2a.server.enabled=false` by default) — publishes a public `GET /.well-known/agent-card.json` and one JSON-RPC endpoint, `POST /api/agent/a2a/v1` (`SendMessage`, `SendStreamingMessage` over SSE on the same URL, `GetTask`, `CancelTask`, `SubscribeToTask`). The pre-1.0 names and `POST /api/agent/a2a/v1/stream` stay served for Argos Supervisor ≤ 0.43 peers.
- **Durable delegations & multi-agent missions** (`/api/agent/a2a/delegations`, `/api/agent/a2a/missions`, `/api/agent/a2a/missions/stream`) — tenant-isolated tracking with SHA-256 evidence hashes, `UntrustedText` wrapping, sequential/parallel orchestration and Micrometer metrics (`/api/agent/a2a/metrics`).
- **Control Center integration** — **Agents A2A** in *Intégrations* and **Délégations A2A** in *Tâches*.

See [the A2A architecture & roadmap](docs/A2A-ROADMAP.md), [A2A configuration](docs/CONFIGURATION.md#protocole-a2a-v101-kexa2a) and [A2A observability](docs/OBSERVABILITE.md#protocole-a2a-v101).

## Multi-model routing, two-phase supervision & Flink SQL Assistant

- **Task-based Model Router (`kex.models.*`)** — routes `CHAT`, `TRIAGE`, `DIAGNOSTIC`, `REASONING`, `CODING`, `SQL`, `EXTRACTION` and `SUMMARIZATION` across multiple endpoints with pre-call capability filtering, per-endpoint Resilience4j circuit breakers (`agent-model-<endpoint>`), deterministic Canary routing, asynchronous Shadow Replay *Mode A* under the isolated `kex-shadow` budget, and `RoutingDecision` traces in chat & Configuration.
- **Two-phase supervision (`kex.agent.supervision.two-phase-reasoning`)** — optional split between MCP tool collection (`DIAGNOSTIC`) and pure JSON synthesis (`REASONING`), keeping every anomaly anchored to Phase 1 tool calls while accommodating reasoner-only endpoints.
- **Governed Flink SQL Assistant** — `POST /api/agent/kafka/sql/assist` (and the panel inside **Intégrations → Cluster Kafka**) generates candidate Flink SQL queries under the `SQL` profile and runs a bounded deterministic read-only MCP validation loop (`VALIDATE`/`EXPLAIN`), never auto-executing anything.
- **Local OpenAI-compatible eval bench** — `scripts/evals-run.sh` / `scripts/evals-run.ps1`, `p50`/`p95` latency scoring and the `kex-reasoner-v1` suite; see [the model routing roadmap](docs/MODEL-ROUTING-ROADMAP.md) and [agent evaluations](docs/AGENT-EVALUATIONS.md).

## Stateful investigations (Evolution 3)

Opt-in (`kex.agent.investigation.enabled=false` by default), a checkpointed investigation engine turns an alert into a governed diagnosis:

- **Explicit state machine** — `OPEN → HYPOTHESES → COLLECTING → EVALUATING → DIAGNOSED → CONFIRMING → VERIFYING → CLOSED`, `ESCALATED` as the exit; checkpoints on file or PostgreSQL (`V16`), bounded by an investigation budget.
- **Computed confidence** — the score is counted from cited tool calls the harness actually observed, never stated by the model; an N2/N3 action always waits for a human (`POST /api/agent/investigations/{id}/confirm`).
- **Three memory compartments** — episodic (closed incidents, scrubbed, `V17`), procedural (approved runbooks) and semantic (declared topology checked against the cluster), served by the local tools `memory_search_similar_incidents`, `memory_get_validated_runbook` and `memory_get_topology`.
- **Alert correlation** — a second alert on the same or a neighbouring node within the window attaches to the open investigation instead of opening another.

See [the Evolution 3 roadmap](docs/EVOLUTION-3-AIOPS-ROADMAP.md) and [configuration](docs/CONFIGURATION.md#kexagentinvestigation-évolution-3-phase-1).

## Application monitoring integration (AMIS v3.0)

Opt-in (`kex.agent.amis.enabled=false` by default), **AMIS** connects Argos Supervisor to multi-tenant Prometheus, Alertmanager and heterogeneous webhook sources without relaxing any isolation or safety invariant:

- **Hardened Push & Pull** — 128-bit opaque webhook endpoints with dual-key rotation and HMAC-SHA256 anti-replay (`202 Accepted`), SSRF & `Redirect.NEVER` protection on outbound Pull, `PromqlGuard` AST validation injecting `enforced_label_matchers`, per-source Resilience4j circuit breakers (`amis-prom-*`) & bulkheads, and Push/Pull reconciliation behind a distributed `CycleLock`.
- **ReDoS-free declarative DSL & four-eyes governance** — JSON Pointer (RFC 6901) + whitelisted transforms on linear-time **RE2/J**, strict lifecycle (`DRAFT → TESTED → SHADOW → ACTIVE → DEPRECATED → RETIRED`) preventing self-promotion, compiled parser caching, and an assisted `DRAFT` mapping proposer (`POST /api/v1/monitoring/formats/unknown/{hash}/propose-mapping`) working from scrubbed `<tool_result trust="untrusted">` samples.
- **Deterministic lifecycle, sharded Outbox & Supervisor bridge** — 256-stripe locking per `(tenantId, canonicalKey)` for monotonic `instanceSeq` and out-of-order protection, 16-shard leased outbox with optional Kafka relay, `AmisAlertIntakeBridge` forwarding `ALERT_FIRING` / `ALERT_RESOLVED` to `AlertIntake` while strictly ignoring `SILENCED`, `INHIBITED` and `REPLAY` events, and `AmisPrometheusClientAdapter` + Virtual-Thread parallel ENF evaluation (`NaN`/empty never equals `0` or `OK`).
- **Dedicated RBAC & lazy-loaded UI** — six isolated roles (`MONITORING_VIEWER`, `MONITORING_OPERATOR`, `MONITORING_ADMIN`, `PARSER_ADMIN`, `RAW_PAYLOAD_READER`, `MONITORING_SERVICE`), PostgreSQL migrations `V23`–`V24` under `shared-memory`, SHA-256 chained audit trail, aggregate SQL summaries without N+1 queries, and a lazy-loaded five-tab **Supervision AMIS** view in the Control Center.

See [the AMIS v3.0 specification](docs/ARGOS-SUPERVISION-AMIS.md), [AMIS configuration](docs/CONFIGURATION.md#supervision-applicative-amis-kexagentamis), [AMIS observability](docs/OBSERVABILITE.md#supervision-applicative-amis-argos_amis_) and [the complete guide](docs/GUIDE-COMPLET-AGENT.md#8-supervision-applicative-amis-v30-multi-prometheus-alertmanager-dsl-sûr-et-performances).
