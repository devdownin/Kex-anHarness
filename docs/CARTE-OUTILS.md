# Carte visuelle et pédagogique des outils de l'agent

> Fait partie de la [suite Argos](https://devdownin.github.io/Argos/) : [Argos Portal](https://github.com/devdownin/Argos) · [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) · **Argos Supervisor** · [Argos Architect](https://github.com/devdownin/myarchitect) · [Argos RAG](https://github.com/devdownin/SpectraLLM)

Ce document présente, de façon visuelle et sans prérequis technique avancé, l'ensemble des outils à
disposition d'**Argos Supervisor**, les garde-fous qui encadrent chaque appel et les correspondances
entre questions métier et outils réels.

Pour la configuration détaillée des règles d'invocation (`denied`, `governed-only`, `read-only`), voir
[`TOOL-CONTROLS.md`](TOOL-CONTROLS.md) et [`MCP.md`](MCP.md). Pour la version Word illustrée, voir
le [guide pédagogique](guide/README.md).

---

## 1. Les quatre familles d'outils

L'agent ne « devine » pas l'état d'un cluster : il dispose de quatre familles d'outils clairement
séparées, avec chacune son disjoncteur et son niveau d'autorisation.

```mermaid
flowchart TB
    kex["Harnais gouverné Argos Supervisor<br/>(Sélection · Politique · Disjoncteurs · Audit)"]

    subgraph F1["1. Outils locaux (interne · disjoncteur local-tool)"]
        mem["Mémoire : remember_fact · recall_facts"]
        inv["Investigations (opt-in) : memory_search_similar_incidents<br/>memory_get_validated_runbook · memory_get_topology"]
        har["Harnais (opt-in) : read_tool_result · discover_tools<br/>invoke_discovered_tool · delegate_diagnostic"]
    end

    subgraph F2["2. Serveurs MCP consommés (disjoncteur mcp-tool-<connexion>)"]
        kaf["Argos Explorer — Exploration, SQL & Audits<br/>kex_list_topics · kex_preview_messages · kex_infer_schema<br/>kex_topic_configuration · kex_trace_key · kex_sql_query · kex_run_audit · kex_get_audit"]
        ops["Argos Explorer — Lag, DLQ & Supervision<br/>kex_consumer_lag · kex_consumer_lag_trend · kex_diagnose_consumer<br/>kex_dlq_diagnosis · kex_dlq_review · kex_topic_policy_review<br/>kex_topic_activity · kex_process_health · kex_flow_health<br/>kex_compare_windows · kex_compare_process_state · kex_incident_evidence"]
        tfm["Prévisions TimesFM (lecture seule)<br/>kex_list_forecastable_metrics · kex_metric_history · kex_forecast_metric<br/>kex_get_forecast_quality · kex_list_predicted_threshold_breaches"]
        spc["SpectraLLM (optionnel)<br/>Autorisés : spectra_search · spectra_list_documents · spectra_preview_document<br/>Refusés par défaut : spectra_ask · spectra_status"]
        aut["Autoroutes (optionnel)<br/>Lecture : consulter_anomalies<br/>Écriture governed-only : declarer_anomalies"]
        dyn["Serveurs dynamiques (HTTP · SSE · stdio isolé)"]
    end

    subgraph F3["3. Argos Supervisor comme serveur MCP (kex.mcp.server.enabled=true)"]
        srv["Lecture & diagnostic : harness_status · harness_overview · harness_alerts<br/>harness_incidents · harness_pending_decisions · harness_diagnose_topic · harness_diagnose_process"]
        srvg["Mutations gouvernées : harness_approve_decision · harness_reject_decision"]
    end

    subgraph F4["4. Pairs multi-agents A2A v1.0.1 (disjoncteur a2a-agent-<id>)"]
        a2a["Registre approuvé ADMIN · JSON-RPC + SSE<br/>Anti-SSRF (Redirect.NEVER) · Anti-boucles (hopCount / visited)<br/>Missions parallèles ou séquentielles MCP + A2A"]
    end

    kex <--> F1
    kex <--> F2
    F3 -->|"Exposé aux IDE & agents tiers"| kex
    kex <--> F4
```

---

## 2. Le parcours gouverné d'un appel d'outil

Le modèle **choisit** un outil et ses arguments ; le harnais **contrôle et exécute** tout le reste
en six étapes successives :

```mermaid
flowchart LR
    S1["1. Sélection<br/>Top-K lexical si activé<br/>(ou catalogue autorisé)"] --> S2["2. Politique<br/>Exclut denied<br/>Cache governed-only au modèle"]
    S2 --> S3["3. Disjoncteur<br/>mcp-tool-&lt;connexion&gt;<br/>local-tool · a2a-agent-&lt;id&gt;"]
    S3 --> S4["4. Troncature<br/>Coupe tête + queue + SHA-256<br/>(ou pagination read_tool_result)"]
    S4 --> S5["5. Enveloppe<br/>&lt;tool_result trust='untrusted'&gt;<br/>Donnée externe, jamais consigne"]
    S5 --> S6["6. Contrôles finaux<br/>Vérif. chiffres (≥ 3 chiffres)<br/>Ancrage outil en supervision"]
```

### Niveaux de gouvernance

| Régime | Qui peut l'appeler ? | Exemples | Garantie |
|---|---|---|---|
| **Lecture seule** | Modèle, supervision, appel direct (selon rôle) | `kex_consumer_lag`, `spectra_search`, `kex_forecast_metric` | Aucune mutation possible côté cluster ou document |
| **Interne / Harnais** | Modèle dans les limites du locataire et du budget | `remember_fact`, `recall_facts`, `read_tool_result` | Borné au propriétaire et au budget partagé |
| **`governed-only`** | **Uniquement** `McpToolCatalog.callGoverned` après validation humaine | `declarer_anomalies`, actions approuvées | Invisible au modèle et bloqué sur l'endpoint direct |
| **`denied`** | Personne (bloqué avant exposition et avant exécution) | `spectra_ask`, `spectra_status` (par défaut) | Évite les doubles coûts LLM et garde la maîtrise des sources |
| **A2A gouverné** | Missions & délégations vers pairs approuvés `ADMIN` | Pairs Argos Supervisor / A2A v1.0.1 | `UNTRUSTED` à la découverte, anti-SSRF, anti-boucles, verdict `PARTIAL` honnête |

---

## 3. Quelle question métier déclenche quel outil ?

| Question posée par l'équipe | Outils mobilisés | Garde-fou appliqué | Ce que vous obtenez |
|---|---|---|---|
| *« Montre la structure et les derniers messages de demo.orders »* | `kex_preview_messages`, `kex_infer_schema` | Lecture seule, données balisées non fiables | Échantillons réels et schéma déduit |
| *« Écris le SQL Flink pour agréger les commandes par statut »* | `POST /api/agent/kafka/sql/assist` (profil `SQL`) | Zéro outil LLM, boucle ≤ 2 corrections MCP `VALIDATE`, **aucune exécution auto** | Requête validée et plan lisible à lancer manuellement |
| *« Le retard d'orders-sync augmente-t-il et pourquoi orders.dlq grossit ? »* | `kex_consumer_lag_trend`, `kex_dlq_review` | Pas de tendance sans 2 relevés complets ; aucun rejeu auto de DLQ | Tendance chiffrée, preuves bornées et runbook déclaré |
| *« Le retard sera-t-il rattrapé avant 10 h, et combien de commandes attendent ? »* | `kex_catch_up_estimate`, `kex_pending_business_keys` | Verdict de l'outil, pas de débit calculé par le modèle ; « au moins N » si la plage n'est pas lue entière | Instant de rattrapage estimé ou motif, objets métier mesurés à côté de l'impact déclaré |
| *« Plusieurs flux sont en retard : cause commune ? Qu'est-ce qui a changé ? »* | `kex_cluster_health`, `kex_recent_changes` | `UNKNOWN` n'est pas `HEALTHY` ; rien n'est affirmé avant `observedSince` | Partitions hors ligne ou sous-répliquées, changements datés entre deux relevés |
| *« Rejoue orders.dlq »* | `REPLAY_MESSAGES` → `kex_dlq_replay` | `governed-only` : jamais par le modèle ; simulation affichée, validation humaine, `planDigest` et clé d'idempotence | Rejeu borné vers la source déclarée, vérifiable avec `kex_consumer_progress` |
| *« Quelles métriques risquent de dépasser leur seuil demain ? »* | `kex_list_predicted_threshold_breaches`, `kex_forecast_metric` | Calcul numérique exclusif à TimesFM ; séries expirées signalées | Quantiles Q10/Q50/Q90, qualité réalisée et explication |
| *« Quelle procédure explique cet incident ? »* | `kex_incident_evidence`, `spectra_search`, `spectra_preview_document` | `spectra_ask` bloqué par défaut ; `X-API-Key` isolée | Diagnostic croisant preuves Kafka et extraits de runbook |
| *« Déclare cette anomalie ou croise deux agents distants »* | `declarer_anomalies`, missions A2A + MCP | Validation humaine + vérification post-action ; verdict `PARTIAL` si 1 branche échoue | Action exécutée sous audit chaîné ou synthèse multi-agents vérifiable |
