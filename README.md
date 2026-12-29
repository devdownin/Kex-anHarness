<div align="center">

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="site/img/brand/supervisor-dark.svg">
  <img src="site/img/brand/supervisor.svg" alt="Argos Supervisor" width="96">
</picture>

# Argos Supervisor

### Monitor. Detect. Correlate. Act.

**Stop asking AI to guess. Give it real tools, and keep the last word.**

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

[Website](https://devdownin.github.io/Kex-anHarness/) · [From alert to action](#from-alert-to-action) · [Who decides what](#who-decides-what) · [Quick start](#quick-start) · [AMIS](#amis-one-intake-for-all-your-alerts) · [Under the hood](#under-the-hood) · [Documentation](#documentation) · [Français](README.fr.md)

</div>

---

It is 3 a.m. Three alerts fire, two of them about the same thing. Someone has to work out what is broken, what changed, and whether restarting that service is safe.

Argos Supervisor is an AI agent built for that moment. It gathers the facts with real tools, shows the evidence behind each hypothesis, and proposes an action. **You approve it, or you don't.** Every step is recorded.

![Argos Supervisor operations center: supervised processes, alerts and decisions waiting for a person](site/img/overview.png)

## From alert to action

```mermaid
flowchart LR
    S["Alerts, metrics,<br/>Kafka, deployments"] --> C["Correlate<br/>related signals"]
    C --> H["Investigate<br/>hypotheses and evidence"]
    H --> D["Diagnose<br/>confidence is computed"]
    D --> P{"A person decides"}
    P -- "approve" --> X["Act, then verify"]
    P -- "reject, with a reason" --> L["Recorded<br/>as feedback"]
    X --> J["Audit trail"]
    L --> J
```

| Step | What the agent does | What it never does |
|---|---|---|
| **Monitor** | Watches the business processes you declare, on demand or on a schedule | Show green when a state could not be read: it says `UNKNOWN` |
| **Detect** | Reads lag, dead letters, Prometheus metrics and forecasts | Turn a missing measurement into zero |
| **Correlate** | Groups the alerts that share a topology link or a time window, with recent deployments beside them | Call a correlation an established cause |
| **Investigate** | Tests hypotheses, step by step, within a budget of calls, tokens and time | Rate its own confidence: the score is computed from recorded tool results |
| **Act** | Proposes the exact call, simulates it, waits, runs it, checks the effect | Send what a model wrote to a write tool without a person |

The investigation engine is optional: switch it on with `kex.agent.investigation.enabled`.

![An investigation: hypotheses, computed confidence and the evidence behind each one](site/img/investigations.png)

## Who decides what

Each action carries a risk level. The level sets the rule, whatever the model's confidence.

| Level | Example | Rule |
|---|---|---|
| **N0** | Read a metric, explain a query | The agent may do it |
| **N1** | Change a log level | Reversible: alone only if you granted that autonomy, otherwise it waits for you |
| **N2** | Restart a deployment | Always needs a person, and a rollback plan |
| **N3** | Purge a topic, alter a schema | Never done by the agent, even if approved |

Approve from the console, from Slack with signed callbacks, or from a phone with the Argos Pocket app. Teams, email and webhooks carry the notifications. The person who approves a monitoring proposal is never the one who applies it.

![An action and a monitoring proposal, both waiting for a person](site/img/proposals.png)

## When it helps

- **An incident with too many alerts.** Get one grouped picture, the likely causes ranked, and the evidence to challenge them.
- **A question about the cluster, in plain words.** *"Is the lag on this group growing?"* The answer cites the tool that measured it, and can show the figures as a table or a chart below the text (`KEX_UI_A2UI_ENABLED=true`).
- **An alert that changes hands.** Take it, leave a note, pass it on. It keeps the same identity until it is resolved, and it is never called resolved while its process went unmeasured.
- **Letting an agent act, within limits.** Open one capability at a time, watch the audit trail, widen it when you trust it.
- **Several Prometheus and Alertmanager servers.** Bring them into one intake, whatever the shape of their messages.
- **Several agents on one mission.** Combine MCP servers and A2A agents, each one approved by an administrator before use.

## Quick start

Next to an [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) you already run, with its MCP server switched on:

```bash
docker run --rm -p 8081:8081 \
  -e ANTHROPIC_API_KEY=sk-ant-... \
  -e KEX_AGENT_API_KEY=choose-a-secret \
  -e KAFKA_EXPLORER_URL=http://host.docker.internal:8080 \
  -e EXPLORER_MCP_AUTH_TOKEN=the-token-set-on-explorer \
  compagnonsdudev/kex-agent-ai:latest
```

Starting from nothing? This brings up Kafka, Argos Explorer, Argos Architect and the agent. The first start builds the last two:

```bash
git clone https://github.com/devdownin/Kex-anHarness.git && cd Kex-anHarness
cp .env.example .env        # fill in KEX_AGENT_API_KEY, EXPLORER_MCP_AUTH_TOKEN and a model key
docker compose up -d
```

Open **`http://localhost:8081`** for the operations center, or **`/app`** for the user workspace, and enter your `KEX_AGENT_API_KEY`. The console is in French.

Anthropic, OpenAI, Google Gemini, Mistral AI, OpenRouter and local engines such as Ollama or vLLM all work. Different models can serve different tasks.

## AMIS: one intake for all your alerts

AMIS, the Monitoring Integration Service, is a module inside Argos Supervisor. It is off by default (`KEX_AGENT_AMIS_ENABLED=true` turns it on) and connects the monitoring you already have.

- **Several Prometheus servers.** Read-only queries, checked before they leave, with each tenant kept to its own data.
- **Alertmanager and custom webhooks.** Authenticated, size-limited, and reconciled so that a lost notification is caught later.
- **Formats nobody planned for.** An unknown message is set aside, and a mapping is drafted from its structure. A second administrator must promote it before it counts.
- **Raw messages kept safely.** Scrubbed before storage by default, or encrypted, and readable by one dedicated role.

![AMIS: Prometheus and webhook sources with their health](site/img/amis.png)

Full specification: [`docs/ARGOS-SUPERVISION-AMIS.md`](docs/ARGOS-SUPERVISION-AMIS.md) (French).

## Under the hood

```mermaid
flowchart LR
    MCP["MCP servers<br/>Kafka, code, documents"] --> CORE
    PROM["Prometheus"] --> AMIS
    AM["Alertmanager<br/>and webhooks"] --> AMIS
    AM --> CORE
    subgraph SUP["Argos Supervisor · :8081"]
        AMIS["AMIS<br/>(optional)"] --> CORE["Supervision and<br/>investigation engine"]
        CORE --- GOV["Risk levels, approvals,<br/>audit"]
        GOV --- UI["Console, REST, A2A"]
    end
    CORE --> LLM["Model of your choice"]
    CORE -. "optional" .-> PG["PostgreSQL"]
    UI --- PEOPLE["Operators"]
```

| Layer | Technologies |
|---|---|
| **Runtime** | Java 21, Spring Boot 4.2, Spring AI 2.1 |
| **Protocols** | MCP (client, and server on request), A2A v1.0.1, A2UI 1.0 |
| **Safety** | Resilience4j, RE2/J, API keys or OIDC, personal data and secrets masked before the model sees them |
| **Storage** | Memory and files by default, PostgreSQL to share state between instances and to chain the audit trail |
| **Interface** | Web console without a build step |

**What it leaves to others.** Argos Supervisor does not store metrics, route alerts or run Kafka queries itself. Prometheus and Alertmanager keep their jobs; Kafka is read through an MCP server.

### Main API entry points

| Need | Endpoint |
|---|---|
| Ask a question | `POST /api/agent/chat`, or `/api/agent/chat/stream` |
| Read supervision and decisions | `/api/agent/supervision/*` |
| Open an investigation from Alertmanager | `POST /api/agent/investigations/alerts` |
| Send a webhook to AMIS | `POST /api/v1/ingestion/webhooks/{endpointId}` |
| Connect another agent | `/.well-known/agent-card.json` and `POST /api/agent/a2a/v1` |

Everything that acts alone or opens a door is **disabled by default**. All settings: [`docs/CONFIGURATION.md`](docs/CONFIGURATION.md).

## Roadmap

| Status | Capability |
|---|---|
| **Implemented** | Supervision and approvals, alert follow-up, investigations (single agent), AMIS core, MCP, A2A, model routing |
| **In Progress** | Evaluating investigations with real models, and measuring the time to a diagnosis |
| **Planned** | Specialised investigation agents, low-risk remediation with delayed checks, object storage and load tests for AMIS |
| **Under Consideration** | Approving an action from the chat, enriching the topology with OpenTelemetry traces |

## Documentation

Most guides are in French.

| I want to… | Read |
|---|---|
| Discover the agent without prerequisites | [`docs/guide/README.md`](docs/guide/README.md) |
| Understand it in depth | [`docs/GUIDE-COMPLET-AGENT.md`](docs/GUIDE-COMPLET-AGENT.md) · [`docs/ARCHITECTURE-LOGICIELLE.md`](docs/ARCHITECTURE-LOGICIELLE.md) |
| Connect tools and control them | [`docs/MCP.md`](docs/MCP.md) · [`docs/CARTE-OUTILS.md`](docs/CARTE-OUTILS.md) · [`docs/TOOL-CONTROLS.md`](docs/TOOL-CONTROLS.md) |
| Follow the investigation engine | [`docs/EVOLUTION-3-AIOPS-ROADMAP.md`](docs/EVOLUTION-3-AIOPS-ROADMAP.md) |
| Connect other agents | [`docs/A2A-ROADMAP.md`](docs/A2A-ROADMAP.md) |
| Choose and route models | [`docs/MODEL-ROUTING-ROADMAP.md`](docs/MODEL-ROUTING-ROADMAP.md) |
| Watch the agent itself | [`docs/OBSERVABILITE.md`](docs/OBSERVABILITE.md) |
| Know the rules it was built on | [`docs/PIEGES.md`](docs/PIEGES.md) · [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) |

## Contributing

Read [`CONTRIBUTING.md`](CONTRIBUTING.md) and the [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md), then check your change:

```bash
./mvnw spotless:apply && ./mvnw verify
```

## License and status

Actively developed: see [`CHANGELOG.md`](CHANGELOG.md) and [`SECURITY.md`](SECURITY.md). [GNU General Public License v3.0 or later](LICENSE). Argos Supervisor was formerly named Kex: the `Kex-anHarness` repository, the `kex-agent-ai` images and the `kex.*` settings keep that name.

---

Argos Supervisor works with any MCP server. Within the [ARGOS suite](https://github.com/devdownin/Argos), it also turns the contracts exported by Argos Architect into monitoring, once a person has approved them.
