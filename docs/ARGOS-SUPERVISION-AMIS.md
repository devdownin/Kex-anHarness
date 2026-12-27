# ARGOS — Spécification technique de la supervision applicative (AMIS)

> Fait partie de la [suite Argos](https://devdownin.github.io/Argos/) : [Argos Portal](https://github.com/devdownin/Argos) · [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) · **Argos Supervisor** · [Argos Architect](https://github.com/devdownin/myarchitect) · [Argos RAG](https://github.com/devdownin/SpectraLLM)

**Fichier :** `docs/ARGOS-SUPERVISION-AMIS.md`
**Version :** 3.0 *(révision critique et enrichissement de la v2.0)*
**Date :** 27 décembre 2026
**Statut :** Architecture cible harmonisée avec la suite ARGOS
**Socle cible :** Java 21, Spring Boot 4.2 *(socle commun avec Argos Supervisor / Spring Framework 7 / Jackson 3)*, PostgreSQL 16+, Flyway, Resilience4j 2.4, RE2/J, OpenAPI 3.1 / RFC 9457 (`ProblemDetail`), Docker / Kubernetes

> [!IMPORTANT]
> **Alignement suite ARGOS (ADR-08).** Argos Supervisor (`Kex-anHarness`) dispose déjà d'un moteur d'investigation (`InvestigationEngine`, `AlertIntake`), d'une ingestion Alertmanager v4 mono-source (`AlertWebhookController`) et d'une lecture Prometheus mono-source à vocabulaire fermé (`PrometheusClient`, `RequirementService`). La spécification fixe la **frontière exacte** entre AMIS et Argos Supervisor pour éviter toute double source de vérité.

> [!NOTE]
> **Points à confirmer avant gel** (versions et comportements non vérifiables depuis ce document) : disponibilité effective de Spring Boot 4.2 et de Resilience4j 2.4 ; comportement de réessai d'Alertmanager sur `429` ; contenu exact de `labels` retournés par `/api/v1/alerts` selon la version de Prometheus (labels externes) ; numéro de migration d'audit chaîné de Supervisor. Registre complet en §23.

---

## 1. Objet, contexte et frontière dans la suite ARGOS

ARGOS est une suite open source dédiée à la supervision des systèmes Kafka et applicatifs, de la conception à l'exécution : **Argos Architect** (contrats & manifestes), **Argos Explorer** (observation Kafka/Flink/TimesFM), **Argos Supervisor** (investigations, conformité ENF, autonomie gouvernée N0–N3) et **Argos Portal** (console unifiée).

Cette spécification définit **AMIS — ARGOS Monitoring Integration Service**, la frontière d'intégration dédiée à la supervision applicative :

- administration multi-tenant de plusieurs serveurs **Prometheus** (Pull) et **Alertmanager** / webhooks externes (Push) ;
- conservation contrôlée et traçable des payloads JSON reçus ;
- détection structurelle, parsing extensible (standard, personnalisé déclaratif, générique prudent) et normalisation dans un **modèle canonique ARGOS versionné** ;
- cycle de vie d'observation technique, déduplication, réconciliation Push/Pull, quarantaine et replay asynchrone ;
- publication fiable vers **Argos Supervisor** et façade multi-Prometheus pour le contrôle des exigences (ENF) et les diagnostics bornés.

### 1.1 Partage explicite des responsabilités (zéro double vérité)

| Domaine | Propriétaire unique | Ce que l'autre composant ne fait pas |
|---|---|---|
| Registre multi-sources Prometheus/Alertmanager, ingestion webhook, parsing, quarantaine, replay | **AMIS** | Argos Supervisor ne maintient plus de registre parallèle de serveurs Prometheus/Alertmanager |
| État d'observation externe d'une alerte (`AlertInstance` : `FIRING`, `RESOLVED`, `STALE`, `UNKNOWN`) et réconciliation Push/Pull | **AMIS** | AMIS n'ouvre ni ne ferme d'investigation métier et ne calcule aucun diagnostic IA |
| Décision d'ouvrir une investigation (y compris pour une alerte `PROMETHEUS_PULL` sans confirmation Push) | **Argos Supervisor** | AMIS fournit l'origine, la confiance de réconciliation et le drapeau `suppression` ; il ne décide pas |
| Investigations à états, corrélation multi-domaines, conformité ENF, décisions N0–N3, mémoire & compétences | **Argos Supervisor** | Supervisor consomme les `AlertEvent` canoniques via `AlertIntake` et interroge Prometheus via la façade AMIS |
| Contrats de supervision & ENF déclarées | **Argos Architect** | AMIS ne modifie jamais les manifestes ni les règles Prometheus |
| Visualisation, administration des sources, quarantaine, replay | **Argos Portal** | L'UI ne stocke aucune logique métier ni aucun secret |

**Isolation des données :** AMIS possède son propre schéma PostgreSQL (base ou schéma dédié, migrations Flyway propres). Aucun accès SQL croisé avec Argos Supervisor : l'échange se fait uniquement par `AlertEvent` (outbox) et par la façade ENF (§14.5).

### 1.2 Principes non négociables

1. **Indépendance du cœur :** le cœur ARGOS ne dépend d'aucun format JSON externe.
2. **Isolation multi-tenant stricte :** toute source, notification, alerte, quarantaine et trace porte un `tenant_id` non nul, issu de l'authentification (`ActorIdentity`) ou de la résolution de l'endpoint, **jamais** d'un champ du payload. Défense en profondeur par *Row-Level Security* PostgreSQL (§11.4).
3. **Traçabilité sans perte silencieuse :** un format inconnu, partiel ou rejeté à l'entrée est tracé. Soit le payload est persisté et mis en quarantaine, soit (rejet pour taille/profondeur) une entrée de **registre de rejets** (métadonnées + empreinte, sans corps) est écrite (§6.5).
4. **Durabilité avant acquittement :** un webhook ne reçoit un `2xx` qu'après commit durable (payload + empreinte SHA-256 + entrée outbox/traitement).
5. **Hygiène des secrets avant persistance :** tout payload est protégé avant stockage durable selon la politique de la source (`SCRUBBED_BEFORE_STORE` par défaut, ou `ENCRYPTED_RAW` chiffré enveloppe pour exigence forensique à rétention courte).
6. **Idempotence et tolérance au désordre :** retransmissions et notifications hors séquence ne créent ni doublon ni résurrection erronée ; chaque transition porte un numéro de séquence par instance (`instanceSeq`, §9.2).
7. **Distinction Push / Pull et absence ≠ résolution :** une source indisponible, une collecte partielle ou une absence de série (`NaN`/`+Inf`/vide) ne clôturent jamais une alerte et ne valent jamais `0` ni `OK`.
8. **Données externes non fiables et validation humaine IA :** aucun contenu reçu ne s'exécute ni n'autorise d'action ; toute proposition de mapping IA naît inactive (`DRAFT`), passe en `SHADOW` et exige validation humaine.
9. **Supprimé ≠ résolu :** une alerte silencée ou inhibée côté Alertmanager reste observée mais est marquée `suppression` ; elle ne déclenche pas d'investigation par défaut (§5.5).

### 1.3 Hypothèses de dimensionnement (à valider avant gel)

| Paramètre | Hypothèse de départ |
|---|---|
| Tenants actifs | `<= 50` |
| Sources par tenant | `<= 20` (dont `<= 10` Prometheus) |
| Notifications webhook | `~ 20/s` en moyenne, pointes `~ 200/s` (tempête d'alertes) |
| Alertes par notification | médiane `< 20`, maximum `500` |
| Alertes actives simultanées (toutes sources) | `<= 50 000` |
| Collecte Pull | 1 requête/min/source (supervision), `5–15 min` (découverte) |

Ces valeurs dimensionnent les index, le partitionnement (§11.5), le nombre de shards d'outbox (§12.2) et les tests de charge (§20.5).

---

## 2. Périmètre

### Inclus

- Registre multi-tenant des sources `PROMETHEUS`, `ALERTMANAGER` et `WEBHOOK_GENERIC` (+ liaison optionnelle Prometheus ↔ Alertmanager).
- Connecteur HTTP Prometheus multi-instance (API `/api/v1`, santé, garde-fous PromQL et compatibilité vocabulaire fermé ENF).
- *(optionnel, v3)* Lecture de l'API Alertmanager v2 (`/api/v2/alerts`, silences, inhibitions) pour qualifier la suppression.
- API de réception des webhooks (Alertmanager v4 et génériques) avec quotas, décompression bornée et reçu détaillé (`truncatedAlerts`).
- Politique de conservation du brut, empreinte SHA-256 et stockage objet S3 optionnel.
- Détecteur structurel déterministe, registre de parseurs versionnés et DSL déclaratif sûr (zéro exécution de code).
- Modèle canonique versionné (`RawNotification`, `AlertEvent`, `AlertInstance`, `SourceHealthEvent`).
- Machine à états (`FIRING`, `RESOLVED`, `STALE`, `UNKNOWN`), garde anti-désordre et matrice de réconciliation Push/Pull.
- Transactional Outbox shardée, workers réplicables, verrou distribué de collecte et abstraction bus (PostgreSQL par défaut, Kafka optionnel).
- Quarantaine, registre de rejets, jobs de replay asynchrones bornés, API REST OpenAPI / RFC 9457, RBAC, audit chaîné, observabilité et *dead-man's switch* (`Watchdog`).
- Façade ENF multi-Prometheus à vocabulaire fermé (§14.5).

### Hors périmètre initial

- Provisionnement ou administration de l'infrastructure Prometheus / Alertmanager.
- Création ou modification automatique des règles d'alerte Prometheus ou des silences Alertmanager.
- Exécution automatique de remédiations (reste sous gouvernance N0–N3 d'Argos Supervisor).
- Activation autonome de parseurs ou mappings proposés par IA.
- Corrélation multi-domaines et diagnostic d'incidents (Argos Supervisor).

---

## 3. Architecture logique et déploiement

```mermaid
flowchart TB
  subgraph EXT["Systèmes externes"]
    P1["Prometheus A"]
    PN["Prometheus N"]
    AM1["Alertmanager A"]
    WHG["Webhooks génériques"]
  end

  subgraph AMIS["AMIS — Monitoring Integration Service"]
    REG["Source Registry (multi-tenant)"]
    PC["Prometheus Connector + Garde PromQL"]
    AMC["Alertmanager API Reader (optionnel)"]
    WH["Webhook Ingestion API"]
    SCRUB["Scrubber / Chiffrement enveloppe"]
    RAW["Raw Payload Store (PG / S3)"]
    DET["Format Detector"]
    PR["Parser Registry (Standard + DSL déclaratif)"]
    NORM["Canonical Normalizer + Lifecycle"]
    REC["Push/Pull Reconciler"]
    QUAR["Quarantaine, registre de rejets & Async Replay"]
    OUT["Transactional Outbox (shardée)"]
  end

  subgraph ARGOS["Suite ARGOS"]
    SUP["Argos Supervisor (AlertIntake / RequirementService)"]
    EXP["Argos Explorer"]
    ARC["Argos Architect"]
    UI["Argos Portal"]
  end

  P1 --> PC
  PN --> PC
  AM1 --> AMC
  REG --> PC
  REG --> WH
  AM1 --> WH
  WHG --> WH
  WH --> SCRUB
  SCRUB --> RAW
  RAW --> DET
  DET --> PR
  DET --> QUAR
  PR --> NORM
  PC --> REC
  AMC --> REC
  NORM --> REC
  REC --> OUT
  QUAR -->|"replay contrôlé"| DET
  OUT -->|"PG worker ou Kafka"| SUP
  PC -. "façade ENF / diagnostic" .-> SUP
  ARC -. "contrats ENF" .-> SUP
  EXP -. "observations Kafka" .-> SUP
  AMIS --> UI
  SUP --> UI
```

### 3.1 Responsabilités des composants

| Composant | Responsabilité |
|---|---|
| `Source Registry` | Identité multi-tenant, configuration, profils d'auth/TLS, `ignored_labels`, labels externes, mapping vers le référentiel ARGOS et santé des sources |
| `Prometheus Connector` | Collecte Pull planifiée (verrou distribué), façade ENF (vocabulaire fermé) et requêtes de diagnostic bornées |
| `Alertmanager API Reader` | *(optionnel)* Lecture `/api/v2/alerts` pour qualifier `suppression` (silencée / inhibée) et confirmer l'état Push |
| `Webhook Ingestion API` | TLS, authentification (Bearer / Basic / OIDC / mTLS / HMAC générique), rate-limit, bornage taille/décompression/profondeur, persistance avant `2xx` |
| `Scrubber / Raw Store` | Calcul SHA-256, masquage pré-persistance ou chiffrement enveloppe, stockage PostgreSQL ou S3 (écriture objet avant commit, GC des orphelins) |
| `Format Detector` | Classification structurelle déterministe et versionnée, gestion explicite de l'ambiguïté |
| `Parser Registry` | Parseurs Java versionnés + mappings déclaratifs JSON Pointer / RE2/J avec cycle `DRAFT -> TESTED -> SHADOW -> ACTIVE` |
| `Canonical Normalizer` | Normalisation sans invention, conversion `endsAt` zéro Go (`0001-01-01T00:00:00Z` → `null`), mapping sévérité et référentiel ARGOS |
| `Lifecycle & Reconciler` | Déduplication par tenant, garde anti-désordre, transitions et réconciliation Push/Pull |
| `Quarantaine & Async Replay` | Stockage structuré des rejets/inconnus/ambigus, regroupement par signature structurelle, jobs de replay audités |
| `Transactional Outbox` | Publication atomique vers PostgreSQL worker (défaut) ou Kafka (opt-in) sans double write |

### 3.2 Stratégie de déploiement et chemin de migration depuis l'existant

- **Déploiement modulaire progressif :** AMIS démarre comme une application Spring Boot 4.2 modulaire (ou module isolé déployable indépendamment), avec séparation stricte par interfaces Java entre ingestion, domaine, persistance et transport.
- **Zéro dépendance Kafka obligatoire :** une petite installation fonctionne avec PostgreSQL seul. Kafka est un adaptateur activable par profil.
- **Migration sans rupture depuis Argos Supervisor (`Kex-anHarness`) :**
  1. **Phase A (cohabitation) :** AMIS expose `/api/v1/monitoring/**` et `/api/v1/ingestion/**` ; un adaptateur côté Supervisor traduit les `AlertEvent` AMIS vers `AlertIntake.receive` / `AlertIntake.resolved` (cooldown anti-tempête LLM existant conservé).
  2. **Phase B (bascule Prometheus) :** `RequirementService` remplace son mono-`PrometheusClient` par la façade ENF d'AMIS (§14.5) en conservant le vocabulaire fermé `RequirementQuery`.
  3. **Phase C (dépréciation) :** `AlertWebhookController` direct sur Supervisor reste disponible pour les déploiements minimalistes sans AMIS ; en multi-sources, Alertmanager pointe vers AMIS (**un seul chemin d'ingestion par source**, ADR-08).
- **Correspondance avec les lots :** Phase A = lots 1–2 + adaptateur du lot 5 ; Phase B = lot 3 ; Phase C = lot 5.
- **Retour arrière :** tant que la phase C n'est pas prononcée, repointer Alertmanager vers `AlertWebhookController` suffit ; l'adaptateur AMIS → Supervisor est désactivable par profil sans migration de données.

---

## 4. Gestion des sources (multi-tenant)

### 4.1 Types de sources

- `PROMETHEUS` : serveur interrogé en Pull (`/api/v1/...`).
- `ALERTMANAGER` : source Push émettant des webhooks Alertmanager v4 (standard ou étendu) ; peut aussi être lue en Pull via `/api/v2` si `base_url` est renseigné.
- `WEBHOOK_GENERIC` : source Push émettant un JSON tiers ou personnalisé, éventuellement signé par HMAC.

Une source `ALERTMANAGER` peut déclarer un `linked_prometheus_source_id` (même `tenant_id`) pour activer la réconciliation Push/Pull (§5.5). Deux sources liées **partagent automatiquement** le `dedup_scope` de la source Alertmanager.

### 4.2 Modèle `MonitoringSource` (harmonisé SQL / YAML)

| Champ | Type logique | Contrainte | Description |
|---|---|---|---|
| `id` | `UUID` | PK | Identifiant technique immuable |
| `tenant_id` | `string` | NOT NULL | Locataire propriétaire |
| `source_key` | `string` | UNIQUE (`tenant_id`, `source_key`) | Identifiant métier stable (ex. `prometheus-prod-paris`) |
| `name` | `string` | NOT NULL | Nom lisible |
| `type` | `enum` | NOT NULL | `PROMETHEUS`, `ALERTMANAGER`, `WEBHOOK_GENERIC` |
| `base_url` | `URI` | Obligatoire si `PROMETHEUS` ; optionnel si `ALERTMANAGER` | URL de base sans `/api/v1`, validée anti-SSRF |
| `webhook_endpoint_id` | `string` | **UNIQUE global**, NOT NULL si source Push | Identifiant opaque aléatoire (≥ 128 bits d'entropie, non devinable) : l'URL ne contient pas le tenant, il doit donc être globalement unique |
| `linked_prometheus_source_id` | `UUID` | FK nullable | Lien vers la source Prometheus |
| `environment` | `string` | NOT NULL | `PRODUCTION`, `PREPRODUCTION`, … |
| `site` | `string` | Nullable | Site, région ou zone |
| `enabled` | `boolean` | NOT NULL, défaut `true` | Activation de la collecte / réception |
| `raw_storage_policy` | `enum` | NOT NULL, défaut `SCRUBBED_BEFORE_STORE` | `SCRUBBED_BEFORE_STORE` ou `ENCRYPTED_RAW` |
| `auth_profile_ref` | `string` | Nullable | Secret externalisé. **Sens dépendant du type :** `PROMETHEUS` = identifiants *sortants* ; `ALERTMANAGER`/`WEBHOOK_GENERIC` = secret *entrant* du webhook (clé active + clé de rotation) |
| `outbound_auth_profile_ref` | `string` | Nullable | Identifiants sortants d'une source `ALERTMANAGER` lue en Pull (`/api/v2`) |
| `tls_profile_ref` | `string` | Nullable | Truststore / certificat mTLS |
| `dedup_scope` | `string` | Défaut `source_key` | Périmètre de déduplication (alertmanagers HA : même valeur) |
| `external_labels` | `JSON object` | Défaut `{}` | Labels externes Prometheus (`external_labels`) à retirer/ajouter pour calculer le `canonical_key` côté Pull (§5.5) |
| `ignored_labels` | `JSON array` | Défaut `[]` | Labels volatils exclus de la clé de déduplication (ex. `pod_uid`, `prometheus_replica`) |
| `labels_mapping` | `JSON object` | Défaut `{}` | Mapping vers le référentiel ARGOS |
| `severity_mapping_id` | `string` | Défaut `default-severity-v1` | Table de mapping de sévérité |
| `pinned_parser_id` / `pinned_parser_version` | `string` | Nullable | Parseur épinglé |
| `expected_repeat_interval` | `duration` | Défaut `4h` | `repeat_interval` Alertmanager attendu pour cette source |
| `stale_after` | `duration` | Défaut `24h` | **Contrainte :** `stale_after >= 2 × expected_repeat_interval`, sinon rejet à la configuration |
| `watchdog_alert_name` | `string` | Nullable (ex. `Watchdog`) | Alerte de vie périodique |
| `watchdog_repeat_interval` | `duration` | Obligatoire si `watchdog_alert_name` | Intervalle de répétition du Watchdog (base de la détection de rupture) |
| `max_payload_bytes` | `int` | Défaut `1048576` | Plafond décompressé |
| `max_alerts_per_payload` | `int` | Défaut `500` | Plafond d'alertes traitées par lot |
| `pull_interval` / `discovery_interval` | `duration` | Défaut `1m` / `10m` | Cadence de collecte (source `PROMETHEUS`) |
| `enforced_label_matchers` | `JSON array` | Défaut `[]` | Matchers injectés dans toute requête PromQL lorsque le Prometheus est **partagé entre tenants** |
| `created_at` / `updated_at` | `timestamptz` | NOT NULL | Audit |

> [!WARNING]
> **Zéro secret en base en clair.** Les `*_profile_ref` ne contiennent que des références résolues via Kubernetes Secrets, Vault ou magasin chiffré ; ils ne sont jamais exposés dans les réponses REST ni les logs.

### 4.3 Exemple de configuration déclarative (aligné sur le modèle)

```yaml
amis:
  sources:
    - tenantId: core-banking
      sourceKey: prometheus-prod-paris
      type: PROMETHEUS
      name: Prometheus Production Paris
      baseUrl: https://prometheus-paris.internal
      environment: PRODUCTION
      site: PARIS
      enabled: true
      authProfileRef: secret-prometheus-paris
      tlsProfileRef: tls-internal-ca
      externalLabels:
        cluster: kafka-prod
        prometheus_replica: replica-0
      pullInterval: 1m
      discoveryInterval: 10m
      enforcedLabelMatchers: []
      labelsMapping:
        application: [app, service, job]
        cluster: [kafka_cluster, cluster]
        topic: [topic]
        consumerGroup: [consumergroup, consumer_group]

    - tenantId: core-banking
      sourceKey: alertmanager-prod
      type: ALERTMANAGER
      name: Alertmanager Production
      baseUrl: https://alertmanager-paris.internal   # optionnel : lecture /api/v2
      environment: PRODUCTION
      site: PARIS
      enabled: true
      linkedPrometheusSourceKey: prometheus-prod-paris
      rawStoragePolicy: SCRUBBED_BEFORE_STORE
      dedupScope: prod-paris-ha
      expectedRepeatInterval: 4h
      staleAfter: 12h
      watchdogAlertName: Watchdog
      watchdogRepeatInterval: 1m
      ignoredLabels: [pod_uid, prometheus_replica]
      severityMappingId: default-severity-v1
      webhook:
        endpointId: 7f3c9a1e5b2d4c8aa6e0b1d9c4f7e312   # généré, opaque
        authProfileRef: secret-alertmanager-prod
        maxPayloadBytes: 1048576
        maxAlertsPerPayload: 500
```

### 4.4 Santé des sources et *Dead-Man's Switch* (`Watchdog`)

Chaque source maintient un état `SourceHealth` (`UP`, `DEGRADED`, `DOWN`, `UNKNOWN`) avec : `last_success_at`, `last_failure_at`, `last_latency_ms`, `consecutive_failures`, `error_category` (`DNS`, `TLS`, `AUTH`, `TIMEOUT`, `HTTP_5XX`, `PARSE`, `WATCHDOG_EXPIRED`) et `last_watchdog_at`.

- **Règle d'or :** une source `DOWN`, `DEGRADED` ou `UNKNOWN` ne provoque **jamais** la résolution implicite de ses alertes actives.
- **Rupture Push :** si `watchdog_alert_name` est configuré, l'absence de réception au-delà de `2 × watchdog_repeat_interval + marge` fait passer la source en `DEGRADED`, puis `DOWN` après `4 × watchdog_repeat_interval`, et émet un `SourceHealthEvent`. Le Watchdog est **consommé par AMIS** (il met à jour `last_watchdog_at`) et n'est **pas** publié comme alerte métier vers Supervisor.
- Les transitions de santé sont publiées via le contrat `SourceHealthEvent` (§9.3).

---

## 5. Connecteur Prometheus — Pull et réconciliation

### 5.1 API HTTP Prometheus prises en charge

Le connecteur privilégie **`POST` (`application/x-www-form-urlencoded`)** pour `/api/v1/query` et `/api/v1/query_range` (évite l'exposition du PromQL dans les journaux d'accès proxy et les limites de longueur d'URL) et vérifie la santé via `/-/ready` et `/api/v1/status/runtimeinfo`.

| Endpoint | Méthode | Usage ARGOS |
|---|---|---|
| `/-/ready` & `/api/v1/status/runtimeinfo` | `GET` | Test de connexion, santé et détection de version |
| `/api/v1/query` | `POST` | Requêtes PromQL instantanées (ENF & diagnostic) |
| `/api/v1/query_range` | `POST` | Historique borné de séries (diagnostic) |
| `/api/v1/alerts` | `GET` | État observé des alertes (`pending` / `firing`) |
| `/api/v1/rules` | `GET` | Règles d'alerte/enregistrement et dernier état d'évaluation |
| `/api/v1/targets` | `GET` | État des cibles de scrape |
| `/api/v1/labels` & `/api/v1/label/{name}/values` | `GET` | Découverte bornée des labels et valeurs |

> `/api/v1/status/config` expose la configuration complète (susceptible de contenir des secrets) : **non utilisé**. Les `external_labels` sont déclarés dans la source (§4.2), pas lus dynamiquement.

### 5.2 Sémantique des réponses Prometheus (pièges réels)

- **Enveloppe :** vérifier `status == "success"` ; conserver et journaliser `warnings`.
- **Valeurs non finies :** une série absente (`result: []`), `NaN`, `+Inf` ou `-Inf` (les valeurs sont des chaînes dans la réponse JSON) est traduite en **absence de mesure** (`OptionalDouble.empty()`), **jamais** en `0` ni en preuve de conformité.
- **`pending` vs `firing` :** une alerte `pending` (clause `for:` non expirée) est conservée comme observation mais **n'est pas** promue en `AlertInstance` `FIRING`.
- **Résultat tronqué :** si la réponse dépasse `maxSeries` ou la taille maximale, le résultat est marqué `truncated = true` et ne peut servir de preuve de conformité ENF.

### 5.3 Modes de collecte et sécurité PromQL

1. **Découverte (verrou distribué) :** règles, targets, métadonnées (`discovery_interval`).
2. **Supervision (verrou distribué) :** `/api/v1/alerts` (`pull_interval`).
3. **Conformité ENF (façade Supervisor) :** **vocabulaire fermé uniquement** (`RequirementQuery`) — aucun PromQL libre issu d'un manifeste.
4. **Diagnostic ad hoc (Supervisor ou `MONITORING_OPERATOR`)**, garde-fous serveur :
   - `timeout` PromQL transmis à Prometheus (ex. `10s`, max `30s`) ;
   - fenêtre `query_range` max (défaut `24h`, max `7d`) et `step` minimal calculé pour `<= 1 000` points par série ;
   - `maxSeries` (ex. `200`) et taille de réponse max (ex. `4 MiB`), troncature signalée ;
   - interdiction des sélecteurs sans filtre ou regex globales non ancrées (`{__name__=~".+"}`) ;
   - **validation par analyse syntaxique PromQL (AST)**, jamais par regex ; en cas d'échec d'analyse, la requête est refusée ;
   - injection obligatoire des `enforced_label_matchers` de la source dans chaque sélecteur lorsque le Prometheus est partagé ;
   - **aucune exécution de PromQL généré par un LLM sans passage par ce validateur** et quotas par locataire.

### 5.4 Résilience et anti-SSRF sortant

- `Redirect.NEVER` sur le client HTTP.
- Validation DNS + filtrage IP (loopback, link-local, métadonnées cloud, sauf allowlist administrateur) à la configuration **et** à chaque connexion (anti DNS rebinding : résolution épinglée sur l'IP validée).
- Disjoncteur Resilience4j par source (`amis-prom-<tenant>-<sourceKey>`), bulkhead par source (ex. 4 appels simultanés), backoff exponentiel avec jitter uniquement sur erreurs transitoires (`timeout`, `502`, `503`, `504`, `429`), jamais sur `400`/`401`/`403`/`422`.

### 5.5 Matrice de réconciliation Push (Alertmanager) / Pull (Prometheus)

Alertmanager fournit un `fingerprint` natif ; `/api/v1/alerts` de Prometheus **n'expose pas de `fingerprint`**. AMIS calcule donc un **`canonical_key`** déterministe côté Push et côté Pull :

`canonical_key = SHA-256( tenant_id | dedup_scope | alertname | sorted(labels_normalisés) )`

avec `labels_normalisés = (labels \ ignored_labels)`, auxquels on applique la **normalisation des labels externes** : côté Push, les `external_labels` ajoutés par Prometheus à l'envoi sont retirés s'ils figurent dans `external_labels` de la source ; côté Pull (qui ne les contient pas), rien n'est retiré. Sans cette étape, les deux clés divergent dès que Prometheus déclare des `external_labels` ; une divergence systématique est détectée par la métrique `argos_amis_reconciliation_mismatches_total{kind="key_divergence"}`.

**Qualification de la suppression :** une alerte silencée ou inhibée n'est **pas** envoyée dans le webhook alors qu'elle reste `firing` côté Prometheus. Pour ne pas la confondre avec une alerte « non routée », AMIS lit (si `base_url` Alertmanager est configuré) `/api/v2/alerts` et renseigne `alert.suppression` ∈ {`NONE`, `SILENCED`, `INHIBITED`, `UNKNOWN`}. Sans lecture API Alertmanager, une alerte Pull-only a `suppression = UNKNOWN`.

| État Push (Alertmanager) | État Pull (`/api/v1/alerts`) | Santé Prometheus | État résultant `AlertInstance` | Note d'audit |
|---|---|---|---|---|
| `firing` | `firing` | `UP` | `FIRING` | Confirmé Push + Pull |
| `firing` | `pending` ou absent | `UP` | `FIRING` *(fenêtre de grâce ex. `3m`)*, puis `UNKNOWN` si divergence persistante | `reconciliation_mismatch`, jamais résolu sans preuve |
| `firing` | *(indisponible)* | `DOWN` / `DEGRADED` | `FIRING` | Aucune résolution implicite |
| `resolved` | absent ou `pending` | `UP` | `RESOLVED` | Résolution confirmée |
| `resolved` | `firing` | `UP` | `UNKNOWN` *(ou `FIRING` si `startsAt` Pull > `endsAt` Push)* | Conflit temporel signalé |
| *(aucun Push)* | `firing` | `UP` | `FIRING`, origine `PROMETHEUS_PULL`, `suppression` renseignée | Alerte non routée/perdue **ou** supprimée : `SILENCED`/`INHIBITED` → pas d'investigation par défaut |
| `firing` silencieux > `stale_after` | absent | `UP` | `STALE` | Expiré par politique, sans prétendre `RESOLVED` |
| `firing` silencieux > `stale_after` | *(indisponible)* | `DOWN` | `UNKNOWN` | Source HS : impossibilité de statuer |

---

## 6. Réception des webhooks (Alertmanager et génériques)

### 6.1 Endpoint et authentification réaliste

```http
POST /api/v1/ingestion/webhooks/{endpointId}
Content-Type: application/json
Authorization: Bearer <secret>
```

- L'identité (`tenant_id`, `source_id`) provient **exclusivement** de la résolution de `{endpointId}` après authentification, jamais d'un champ du JSON.
- **Mécanismes supportés :**
  - **Alertmanager natif :** `Authorization: Bearer` (**double clé** pour rotation sans coupure), `Basic`, OAuth2 `client_credentials` (OIDC JWT) ou **mTLS**. *(Alertmanager ne signe pas le corps par HMAC.)*
  - **`WEBHOOK_GENERIC` :** les précédents **plus** HMAC-SHA256 optionnel avec horodatage (`X-Argos-Timestamp`, fenêtre anti-rejeu configurable ex. `±5 min`, comparaison en temps constant, mémorisation des signatures vues sur la fenêtre pour interdire le rejeu exact).
- **Réponse uniforme anti-énumération :** endpoint inconnu, source désactivée et secret invalide renvoient la **même** réponse (`401`), avec la cause réelle uniquement dans l'audit interne.

### 6.2 Chaîne synchrone de réception (cible p95 < 100 ms)

1. Appliquer le limiteur de débit par IP/endpoint (avant l'authentification coûteuse ; `429` + `Retry-After`).
2. Vérifier TLS, authentification (clé active ou de rotation) et résolution `{endpointId}` → source active.
3. Limiteur de débit par tenant.
4. Vérifier `Content-Type` (`application/json` ou `+json`, sinon `415`).
5. Si `Content-Encoding: gzip`, décompresser avec **plafond strict sur les octets décompressés** (anti *zip bomb*).
6. Lire le corps, calculer `sha256_raw` sur les **octets du corps JSON décompressé** (choix documenté : l'empreinte porte sur le contenu exploité, pas sur l'encodage de transport).
7. Valider la syntaxe JSON et les contraintes structurelles Jackson (`StreamReadConstraints` : profondeur max `32`, longueur max de chaîne, taille max du document).
8. Compter les alertes. Au-delà de `max_alerts_per_payload`, **ne pas rejeter** : conserver le lot et marquer `overflow_count` (§6.3).
9. Appliquer la politique de stockage brut (`SCRUBBED_BEFORE_STORE` ou `ENCRYPTED_RAW`). Si le corps dépasse le seuil objet, écrire d'abord l'objet S3 sous clé adressée par contenu (`sha256_stored`) ; les objets orphelins (échec avant commit) sont purgés par un GC périodique.
10. **Dans une transaction PostgreSQL unique :** insérer `raw_notification` (`status = RECEIVED`, `truncated_by_sender`, `overflow_count`) et l'entrée de traitement.
11. Retourner **`202 Accepted`** (`notificationId`, `receivedAt`, `truncatedBySender`) **uniquement après commit durable**.

### 6.3 Sémantique des réponses HTTP (compatible avec les réessais Alertmanager)

Alertmanager considère tout `2xx` comme un succès, ne réessaie pas les `4xx` (hors cas à confirmer pour `429`) et réessaie les `5xx`. **Conséquence de conception : un `4xx` renvoyé à Alertmanager équivaut à une perte définitive de la notification.** Les `4xx` sont donc réservés aux erreurs non récupérables par l'émetteur.

| Situation | Code HTTP | Effet |
|---|---|---|
| Lot valide, durablement persisté (y compris format inconnu ou dépassement du nombre d'alertes → quarantaine/overflow) | **`202 Accepted`** | Succès ; traitement asynchrone |
| Token/mTLS invalide, endpoint inconnu ou source désactivée | `401 Unauthorized` (uniforme) | Rejet + audit sécurité |
| `Content-Type` non JSON | `415` | Rejet immédiat |
| Taille décompressée > `max_payload_bytes` | `413` + entrée au registre de rejets | Rejet explicite avec plafond attendu |
| JSON corrompu ou profondeur > 32 | `400` (`ProblemDetail`) + registre de rejets | Rejet contrôlé |
| Débit dépassé | `429` + `Retry-After` | Réessai selon l'émetteur |
| PostgreSQL ou stockage objet requis indisponible | `503` | **Aucun acquittement trompeur** ; réessai émetteur |

> [!NOTE]
> **Lot partiellement défectueux.** Dans un lot de 20 alertes dont 1 sans `alertname`, les 19 valides sont normalisées et la 20e est mise en quarantaine unitaire. Un lot n'est jamais rejeté en `400`/`500` pour un défaut unitaire.
> **Recommandation de configuration Alertmanager :** renseigner `max_alerts` dans `webhook_configs` à une valeur `<= max_alerts_per_payload` ; le surplus est alors tronqué côté émetteur et signalé par `truncatedAlerts`.

### 6.4 Gestion explicite de `truncatedAlerts` et `overflow`

- `truncatedAlerts > 0` (émetteur) et `overflow_count > 0` (AMIS) sont enregistrés dans `raw_notification`, propagés dans `AlertEvent.provenance` et comptés (`argos_amis_webhook_truncated_alerts_total`, `argos_amis_webhook_overflow_alerts_total`).
- Un lot tronqué ou en dépassement ne prouve jamais une vue complète : **aucune alerte absente d'un tel lot ne peut être déduite résolue**, et un avertissement explicite est transmis à Supervisor.

### 6.5 Registre de rejets (*rejection ledger*)

Tout rejet `4xx` pour cause de taille, profondeur ou JSON invalide écrit une ligne `ingestion_rejection` : `tenant_id`, `source_id`, `received_at`, `reason`, `size_bytes`, `sha256_raw` si calculable, `remote_addr_hash`. **Aucun corps n'est conservé.** Cela préserve le principe « pas de perte silencieuse » sans stocker de contenu non validé. Rétention : 30 jours.

---

## 7. Détection des formats JSON

### 7.1 Pipeline en 5 étapes isolées

1. **Validation syntaxique & bornes structurelles** (synchrone).
2. **Détection de famille de format** (déterministe, sans LLM).
3. **Validation de schéma** (JSON Schema 2020-12 ou contrat du parseur).
4. **Extraction unitaire** (une notification → `0..N` alertes + erreurs unitaires).
5. **Normalisation canonique** (sévérité, dates, référentiel ARGOS, provenance).

### 7.2 Classification des formats

| Format | Signification | Suite du traitement |
|---|---|---|
| `PROMETHEUS_ALERTMANAGER_V4` | Webhook Alertmanager v4 standard (`version == "4"`, `alerts[]`, `receiver`, `status`) | Parseur `alertmanager-v4` |
| `PROMETHEUS_ALERTMANAGER_CUSTOM` | Structure v4 avec extensions reconnues | Parseur custom associé à la source ou `alertmanager-v4` + `extensions` |
| `PROMETHEUS_API_ALERTS` | Réponse de `/api/v1/alerts` | Parseur `prometheus-api-alerts` |
| `CUSTOM_DECLARED_FORMAT` | Format reconnu par un mapping déclaratif validé | Parseur déclaratif |
| `GENERIC_ALERT_JSON` | Structure générique exploitable sans ambiguïté | Parseur générique prudent |
| `PARTIALLY_RECOGNIZED` | Une partie exploitable, le reste incertain | Alertes sûres émises + quarantaine du reste |
| `UNKNOWN_JSON` | JSON valide, aucune correspondance sûre | Quarantaine + **signature structurelle** |
| `INVALID_JSON` | JSON syntaxiquement invalide | Rejeté à l'entrée (`400`), consigné au registre de rejets |

### 7.3 Signature structurelle

Pour tout `UNKNOWN_JSON`, AMIS calcule `structure_hash` = SHA-256 de l'arbre des chemins de clés et de leurs types JSON, **sans aucune valeur**. Les tableaux sont normalisés (types des éléments dédupliqués, cardinalité ignorée) pour que deux lots de tailles différentes aient la même signature. Cela regroupe 10 000 notifications inconnues d'un même outil en un seul groupe de format (§19).

---

## 8. Registre de parseurs extensible et DSL déclaratif sûr

### 8.1 Contrat Java

> Avec Jackson 3, `JsonNode` provient de `tools.jackson.databind` (et non plus de `com.fasterxml.jackson.databind`).

```java
public interface AlertPayloadParser {
    String parserId();
    String parserVersion();
    int priority();
    ParserSupportResult supports(JsonNode payload, SourceContext source);
    ParseResult parse(JsonNode payload, ParseContext context);
}

public enum ParseStatus { SUCCESS, PARTIAL, FAILED }

public record ParseResult(
        ParseStatus status,
        List<ExtractedAlert> extracted,
        List<RejectedItem> rejectedItems,   // quarantaine unitaire
        List<String> warnings) {}
```

Un parseur est **pur et sans effet de bord** (pas d'I/O, pas d'horloge système), ce qui rend le replay et le mode `SHADOW` déterministes.

### 8.2 Ordre de résolution déterministe

1. Parseur épinglé sur la source (`pinned_parser_id` + version).
2. Parseurs natifs spécifiques versionnés (`alertmanager-v4`, `prometheus-api-alerts`).
3. Mappings déclaratifs actifs (`ACTIVE`) rattachés à la source ou au profil.
4. Parseur générique prudent.
5. **Ambiguïté :** deux parseurs de même priorité avec compatibilité équivalente → quarantaine (`AMBIGUOUS_PARSER`), jamais de choix arbitraire.

### 8.3 DSL déclaratif pour formats personnalisés (zéro exécution de code)

- **Extraction :** JSON Pointer (RFC 6901) ou sous-ensemble JSONPath en lecture seule (aucun filtre-script, SpEL, Groovy ou JS).
- **Transformations (liste blanche fermée) :** `trim`, `lowercase`, `uppercase`, `iso8601_parse`, `epoch_ms_parse`, `map_lookup`, `coalesce`, `regex_extract`.
- **`regex_extract` :** moteur à temps linéaire **RE2/J** obligatoire (le moteur `java.util.regex` est à retour arrière et expose au ReDoS), longueur de motif et de l'entrée bornées, timeout strict.
- **Cycle de vie :**

```mermaid
stateDiagram-v2
  [*] --> DRAFT: création humaine ou proposition IA
  DRAFT --> TESTED: validation schéma + jeu d'exemples
  TESTED --> SHADOW: activation observation seule (PARSER_ADMIN)
  SHADOW --> ACTIVE: promotion après zéro régression (PARSER_ADMIN)
  ACTIVE --> DEPRECATED: nouvelle version active
  SHADOW --> DRAFT: ajustement requis
  ACTIVE --> RETIRED: retrait / rollback audité
  DEPRECATED --> RETIRED: fin de support
```

- **`SHADOW` :** le parseur tourne en parallèle sur le trafic réel, enregistre ses écarts dans `parser_shadow_result` (extraction comparée à celle du parseur actif) et **ne publie jamais** d'`AlertEvent`. Critère de promotion par défaut : ≥ `1 000` payloads ou `7 jours`, 0 écart non expliqué, 0 exception.

---

## 9. Modèle canonique ARGOS

### 9.1 Concepts fondamentaux

- `RawNotification` : message HTTP reçu, empreinte `sha256_raw`, métadonnées de transport expurgées.
- `AlertEvent` : événement canonique immuable d'observation ou de transition.
- `AlertInstance` : état courant d'une alerte suivie par `(tenant_id, canonical_key)`.
- `SourceHealthEvent` : changement de santé d'une source.

### 9.2 Contrat `AlertEvent` (v3.0)

`eventType` : `ALERT_FIRING`, `ALERT_UPDATED`, `ALERT_RESOLVED`, `ALERT_STALE`, `ALERT_UNKNOWN`.

```json
{
  "eventId": "01945f2c-9a1b-7c3d-8e4f-1234567890ab",
  "schemaVersion": "3.0",
  "eventType": "ALERT_FIRING",
  "tenantId": "core-banking",
  "occurredAt": "2026-12-27T05:00:00Z",
  "receivedAt": "2026-12-27T05:00:03Z",
  "instanceSeq": 1,
  "source": {
    "sourceId": "b8c4e1a2-7c90-4f12-9a31-0f4c2e8a1b10",
    "sourceKey": "alertmanager-prod",
    "sourceType": "ALERTMANAGER",
    "environment": "PRODUCTION",
    "site": "PARIS",
    "receiver": "argos-critical",
    "externalUrl": "https://alertmanager-paris.internal"
  },
  "alert": {
    "canonicalKey": "sha256:9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
    "cycleId": "cyc-20261227T050000Z-01",
    "fingerprint": "abc123def456",
    "groupKey": "{}:{alertname=\"KafkaConsumerLag\"}",
    "name": "KafkaConsumerLag",
    "status": "FIRING",
    "suppression": "NONE",
    "severityRaw": "warning",
    "severityNormalized": "WARNING",
    "severityMappingId": "default-severity-v1",
    "startsAt": "2026-12-27T05:00:00Z",
    "endsAt": null,
    "generatorUrl": "https://prometheus-paris.internal/graph?g0.expr=kafka_consumergroup_lag"
  },
  "resource": {
    "application": "PAYMENT",
    "cluster": "kafka-prod",
    "namespace": "production",
    "instance": "consumer-01",
    "topic": "demo.orders",
    "consumerGroup": "payment-cg",
    "mappingConfidence": "EXACT"
  },
  "description": {
    "summary": "Consumer lag élevé",
    "details": "Le retard du consumer dépasse le seuil défini."
  },
  "labels": {
    "alertname": "KafkaConsumerLag",
    "severity": "warning",
    "topic": "demo.orders",
    "consumergroup": "payment-cg"
  },
  "annotations": {
    "summary": "Consumer lag élevé"
  },
  "provenance": {
    "rawNotificationId": "01945f2c-9a10-7000-8000-000000000001",
    "rawSha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
    "truncatedBySender": 0,
    "overflowCount": 0,
    "scrubbedFields": ["alert.generatorUrl"],
    "parserId": "alertmanager-v4",
    "parserVersion": "2.0.0",
    "normalizerVersion": "3.0.0",
    "origin": "ALERTMANAGER_PUSH",
    "reconciliation": "CONFIRMED_PUSH_PULL"
  },
  "extensions": {}
}
```

`provenance.origin` ∈ `ALERTMANAGER_PUSH`, `PROMETHEUS_PULL`, `WEBHOOK_GENERIC`, `REPLAY`. `provenance.reconciliation` ∈ `CONFIRMED_PUSH_PULL`, `PUSH_ONLY`, `PULL_ONLY`, `MISMATCH`, `NOT_APPLICABLE`.

**`instanceSeq` :** entier strictement croissant par `(tenant_id, canonical_key)`, attribué dans la transaction qui écrit la transition. Il est la **seule** base de l'ordre des transitions pour le consommateur (§12.2).

**Politique de compatibilité :** à l'intérieur d'une version majeure de `schemaVersion`, seuls des ajouts de champs optionnels sont permis ; les consommateurs (adaptateur Supervisor) appliquent la lecture tolérante (champs inconnus ignorés). Un changement incompatible exige une nouvelle version majeure et une période de double publication (topic ou en-tête de version).

### 9.3 Contrat `SourceHealthEvent`

```json
{
  "eventId": "01945f2c-aaaa-7c3d-8e4f-1234567890ab",
  "schemaVersion": "3.0",
  "eventType": "SOURCE_HEALTH_CHANGED",
  "tenantId": "core-banking",
  "occurredAt": "2026-12-27T05:10:00Z",
  "source": { "sourceId": "b8c4e1a2-7c90-4f12-9a31-0f4c2e8a1b10", "sourceKey": "alertmanager-prod", "sourceType": "ALERTMANAGER" },
  "previousState": "UP",
  "currentState": "DEGRADED",
  "errorCategory": "WATCHDOG_EXPIRED",
  "since": "2026-12-27T05:08:00Z"
}
```

### 9.4 Règles de normalisation critiques

- **Date zéro Go (`endsAt`) :** `"0001-01-01T00:00:00Z"` (et toute date `<= 1970-01-01T00:00:00Z`) → `null`.
- **Sévérité :** `CRITICAL`, `HIGH`, `WARNING`, `INFO`, `UNKNOWN` ; valeur absente/inconnue → **`UNKNOWN`**, jamais `INFO` ; `severityRaw` et `severityMappingId` toujours conservés.
- **Horodatages :** `occurredAt` = `startsAt` (ou `endsAt` si `RESOLVED`) ; si absent ou futur au-delà de `+5 min`, avertissement `CLOCK_SKEW` et repli sur `receivedAt` pour le tri technique.
- **Référentiel :** `mappingConfidence` ∈ `EXACT`, `AMBIGUOUS` (aucun lien forcé), `UNMAPPED` (labels bruts conservés).
- **Masquage URL :** les paramètres sensibles de `generatorUrl` / `externalUrl` (`token=`, `sig=`, `password=`, `api_key=`, `X-Amz-Signature=`) sont masqués (`url_query_secret`) avant persistance et émission.
- **Cardinalité des labels :** les labels et annotations sont plafonnés (nombre, longueur de clé/valeur) ; le dépassement est tronqué avec avertissement `LABELS_TRUNCATED`, jamais rejeté.

---

## 10. Cycle de vie, déduplication et protection hors séquence

### 10.1 Machine à états complète (`AlertInstance`)

```mermaid
stateDiagram-v2
  [*] --> FIRING: notification firing / pull firing
  [*] --> UNKNOWN: payload partiel ou statut ambigu
  FIRING --> FIRING: répétition / mise à jour (même cycle)
  FIRING --> RESOLVED: notification resolved vérifiée
  FIRING --> STALE: silence > stale_after (source UP)
  FIRING --> UNKNOWN: conflit Push/Pull ou source HS prolongée
  STALE --> FIRING: nouvelle observation firing
  STALE --> RESOLVED: résolution explicite
  STALE --> UNKNOWN: contradiction ou source HS
  UNKNOWN --> FIRING: observation firing cohérente
  UNKNOWN --> RESOLVED: résolution explicite cohérente
  UNKNOWN --> STALE: aucune observation > stale_after (source UP)
  RESOLVED --> FIRING: nouveau cycle (startsAt > last_ends_at)
```

### 10.2 Règles de déduplication et anti-désordre

- **Identité d'instance :** `(tenant_id, canonical_key)` ; `canonical_key` défini en §5.5. Par défaut `dedup_scope = source_key` ; deux Alertmanager HA envoyant les mêmes alertes reçoivent le même `dedup_scope`.
- **Identité de cycle (`cycle_id`) :** nouvel identifiant lors de `[*] -> FIRING` ou `RESOLVED -> FIRING`.
- **Garde anti-désordre :**
  - instance `RESOLVED` avec `last_ends_at = T2` et `firing` retardé de `startsAt <= T2` → événement tardif (`LATE_DUPLICATE`), l'instance **n'est pas** rouverte ;
  - deux `firing` du même cycle : labels/annotations mis à jour seulement si `occurredAt >= last_occurred_at`.
- **Concurrence sur une même instance :** la mise à jour de `alert_instance` se fait sous verrou de ligne (`SELECT ... FOR UPDATE`) ou verrou consultatif sur `hash(tenant_id, canonical_key)`, afin que deux workers ne produisent jamais deux transitions concurrentes avec le même `instanceSeq`.

---

## 11. Persistance et schéma logique

### 11.1 Tables PostgreSQL (Flyway)

| Table | Rôle | Contraintes / Index clés |
|---|---|---|
| `monitoring_source` | Registre multi-tenant des sources | `UNIQUE (tenant_id, source_key)`, `UNIQUE (webhook_endpoint_id)` |
| `source_health` | Santé courante et *watchdog* | PK `source_id` |
| `raw_notification` | Payload brut/masqué/chiffré + métadonnées | PK `id`, `INDEX (tenant_id, source_id, received_at DESC)`, `INDEX (sha256_raw)` |
| `ingestion_rejection` | Registre de rejets (sans corps) | `INDEX (tenant_id, received_at DESC)` |
| `payload_detection` | Résultat de détection + `structure_hash` | FK `raw_notification_id`, `INDEX (tenant_id, format, structure_hash)` |
| `parser_definition` | Parseurs Java et mappings déclaratifs versionnés | `UNIQUE (tenant_id, parser_id, version)` |
| `parser_shadow_result` | Écarts d'exécution `SHADOW` | `INDEX (parser_definition_id, created_at DESC)` |
| `alert_instance` | État courant et cycle actif | `UNIQUE (tenant_id, canonical_key)`, `INDEX (tenant_id, status, severity_normalized)` |
| `alert_instance_history` | Journal append-only des transitions | `INDEX (alert_instance_id, instance_seq)` |
| `alert_event` | Événements canoniques émis | partitionné (§11.5), `INDEX (tenant_id, occurred_at DESC)` |
| `outbox_event` | File transactionnelle de publication | `INDEX (shard, status, next_attempt_at)` ; clé d'ordre `(partition_key, instance_seq)` |
| `quarantine_item` | Payloads/alertes en quarantaine + motif | `INDEX (tenant_id, status, structure_hash, created_at DESC)` |
| `replay_job` | Suivi asynchrone des replays | `INDEX (tenant_id, status, created_at DESC)` |
| `processing_attempt` | Historique immuable des tentatives/replays | FK `raw_notification_id` |
| `distributed_lock` | Verrou distribué de collecte et de shards d'outbox | PK `lock_name` (`locked_until`, `owner_id`) |
| `audit_entry` | Audit chaîné par SHA-256 (modèle équivalent à celui de Supervisor, **schéma propre à AMIS**) | `INDEX (tenant_id, seq)` |

### 11.2 Politique de stockage brut

- `sha256_raw` calculé avant toute transformation (sur le corps décompressé, §6.2).
- **`SCRUBBED_BEFORE_STORE` (défaut) :** corps passé au scrubber, chemins masqués consignés dans `scrubbed_fields`, corps nettoyé en `BYTEA` ou sur S3 (`object_uri`, `size_bytes`, `sha256_stored`) au-delà d'un seuil (ex. `64 KiB`).
- **`ENCRYPTED_RAW` (opt-in forensique) :** chiffrement enveloppe (AES-256-GCM + clé de données rotative adossée à un KMS), lecture réservée à `RAW_PAYLOAD_READER` avec motif obligatoire audité, rétention courte (défaut `7 j`).

### 11.3 Politiques de rétention (indicatives, configurables)

| Donnée | Rétention par défaut | Remarque |
|---|---|---|
| `raw_notification` (`ENCRYPTED_RAW`) | `7 jours` | Purge sous verrou distribué + audit |
| `raw_notification` (`SCRUBBED_BEFORE_STORE`) | `30 jours` | **Épinglé (*pinned*) tant qu'un `quarantine_item` ouvert ou un `replay_job` actif le référence** |
| `quarantine_item` non résolu / résolu | `90 jours` / `30 jours` | Le payload référencé reste conservé tant que l'item est ouvert ; à la clôture, retour à la rétention normale |
| `ingestion_rejection` | `30 jours` | Aucun corps |
| `alert_event` & `alert_instance_history` | `180 jours` | Partitions mensuelles détachées puis supprimées |
| `outbox_event` (publié) | `7 jours` | Nettoyage périodique |
| `audit_entry` | `365 jours` minimum | Export/archivage vérifié avant purge |

> Les labels et annotations d'alertes peuvent contenir des données personnelles (noms d'utilisateurs, identifiants clients). Les rétentions ci-dessus doivent être validées avec le DPO ; la purge d'un tenant (offboarding) supprime toutes ses données et est tracée.

### 11.4 Isolation multi-tenant en profondeur (RLS)

Toutes les tables portant `tenant_id` activent le *Row-Level Security* PostgreSQL : la connexion applicative positionne `SET LOCAL app.tenant_id = :tenantId` en début de transaction et les politiques `USING (tenant_id = current_setting('app.tenant_id'))` interdisent toute lecture ou écriture inter-tenant, même en cas de bug de requête. Les tâches transverses (outbox, purge, collecte) utilisent un rôle de service distinct, audité, autorisé à contourner RLS uniquement sur des opérations non applicatives.

### 11.5 Partitionnement

Les tables volumineuses (`alert_event`, `alert_instance_history`, `raw_notification`) sont partitionnées par mois sur `occurred_at` / `received_at`. **Contrainte PostgreSQL :** toute clé unique ou primaire d'une table partitionnée doit inclure la colonne de partition ; la clé primaire de `alert_event` est donc `(event_id, occurred_at)` et l'idempotence par `event_id` seul est assurée par une table d'index global `event_id_registry` ou, à défaut, par l'unicité `(tenant_id, canonical_key, instance_seq)` portée par `alert_instance_history`.

---

## 12. Traitement asynchrone, Outbox et concurrence multi-réplicas

### 12.1 Abstraction transport

```java
public interface AlertEventPublisher {
    PublishResult publish(OutboxRecord record);
}
```

- **Mode PostgreSQL seul (défaut) :** livraison vers l'adaptateur `AlertIntake` de Supervisor (in-process ou HTTP interne authentifié, `X-Idempotency-Key: <eventId>`).
- **Mode Kafka (opt-in) :** topics `argos.monitoring.raw`, `argos.monitoring.normalized`, `argos.monitoring.health`, `argos.monitoring.quarantine`, clé de partition `tenant_id + ":" + canonical_key`.

### 12.2 Concurrence multi-réplicas et ordre

- **Outbox shardée :** chaque événement reçoit `shard = hash(partition_key) mod N` (défaut `N = 16`). Un worker acquiert un bail de shard (`distributed_lock`), ce qui préserve l'ordre de création au sein d'un shard.
- **Prélèvement avec bail (transaction courte, publication hors transaction) :**

```sql
UPDATE outbox_event o
SET status = 'LEASED', leased_by = :worker,
    leased_until = now() + interval '60 seconds', attempts = o.attempts + 1
WHERE o.id IN (
  SELECT id FROM outbox_event
  WHERE shard = :shard
    AND ((status = 'PENDING' AND next_attempt_at <= now())
      OR (status = 'LEASED'  AND leased_until   <  now()))
  ORDER BY created_at
  LIMIT 50
  FOR UPDATE SKIP LOCKED)
RETURNING o.*;
```

  Un worker tué brutalement est repris à l'expiration du bail ; l'événement est publié, puis marqué `PUBLISHED` dans une seconde transaction.
- **Ordre :** la livraison est **at-least-once** et l'ordre n'est garanti que « au mieux » en mode PostgreSQL (un événement en réessai peut être dépassé par un suivant). Les consommateurs **doivent** appliquer la garde `instanceSeq` : un événement dont `instanceSeq` est inférieur ou égal au dernier appliqué pour `(tenant_id, canonical_key)` est ignoré (rejeu) ; un trou de séquence déclenche une relecture de l'état courant via `GET /alerts/{id}`. En mode Kafka, l'ordre par clé est garanti par la partition.
- **Collecte Pull :** chaque source est protégée par un verrou distribué `distributed_lock` renouvelé (aucun `@Scheduled` nu sans verrou).
- **Idempotence consommateur :** par `eventId` et `(tenant_id, canonical_key, instanceSeq)`.

---

## 13. Quarantaine et replay asynchrone

### 13.1 Motifs normalisés

`UNKNOWN_FORMAT`, `PARTIAL_EXTRACTION`, `AMBIGUOUS_PARSER`, `SCHEMA_VALIDATION_FAILED`, `NORMALIZATION_ERROR`, `MISSING_REQUIRED_FIELD`, `ALERT_OVERFLOW`, `RETRY_EXHAUSTED`.

### 13.2 Jobs de replay asynchrones et bornés

- `POST /api/v1/monitoring/replay-jobs` crée un `replay_job` borné : critères (`sourceId`, `structureHash`, `quarantineIds` ou fenêtre ≤ `7 j`), plafond de volume (ex. `10 000`), `parserId` + `parserVersion` explicites, mode `DRY_RUN` ou `APPLY`, motif obligatoire.
- Le worker est idempotent, crée une nouvelle `processing_attempt` sans écraser l'historique, met à jour `processed / succeeded / failed` et supporte l'annulation.
- **Sécurité de l'état :** un replay `APPLY` produit des événements d'origine `REPLAY` et applique la garde anti-désordre (§10.2) : un replay ne peut ni rouvrir une alerte résolue plus récemment, ni écraser une transition plus récente que le payload rejoué. Les événements `REPLAY` n'ouvrent pas d'investigation par défaut côté Supervisor.
- Quotas : un seul replay `APPLY` actif par tenant.

---

## 14. API REST AMIS (OpenAPI 3.1 & RFC 9457)

Toutes les routes sont multi-tenant (filtrées par `ActorIdentity`), paginées (`cursor` ou `page`/`size` ≤ `100`), horodatées ISO 8601 UTC, et retournent leurs erreurs en **RFC 9457** (`application/problem+json`) avec `correlationId` et `errorCode`. Les rôles utilisent la nomenclature unique du §15.

### 14.1 Sources et requêtes Prometheus

| Méthode | Route | Rôle min. | Fonction |
|---|---|---|---|
| `GET` | `/api/v1/monitoring/sources` | `MONITORING_VIEWER` | Lister les sources du locataire |
| `POST` | `/api/v1/monitoring/sources` | `MONITORING_ADMIN` | Créer une source (validation SSRF + contraintes §4.2) |
| `GET` | `/api/v1/monitoring/sources/{id}` | `MONITORING_VIEWER` | Lire une source (sans secrets) |
| `PUT` | `/api/v1/monitoring/sources/{id}` | `MONITORING_ADMIN` | Modifier une source |
| `DELETE` | `/api/v1/monitoring/sources/{id}` | `MONITORING_ADMIN` | Désactiver (défaut) ou supprimer selon politique |
| `POST` | `/api/v1/monitoring/sources/{id}/rotate-secret` | `MONITORING_ADMIN` | Démarrer / clore une rotation de secret entrant (clé primaire ↔ secondaire) |
| `POST` | `/api/v1/monitoring/sources/{id}/test` | `MONITORING_OPERATOR` | Tester connexion, TLS, auth et version |
| `GET` | `/api/v1/monitoring/sources/{id}/health` | `MONITORING_VIEWER` | Santé détaillée, latence, état *watchdog* |
| `POST` | `/api/v1/monitoring/sources/{id}/query` | `MONITORING_OPERATOR` | PromQL de diagnostic borné (§5.3) |

### 14.2 Webhooks et réceptions

| Méthode | Route | Rôle min. | Fonction |
|---|---|---|---|
| `POST` | `/api/v1/ingestion/webhooks/{endpointId}` | `INGESTION` (secret endpoint) | Recevoir un webhook (`202`) |
| `GET` | `/api/v1/ingestion/notifications` | `MONITORING_VIEWER` | Rechercher les réceptions |
| `GET` | `/api/v1/ingestion/notifications/{id}` | `MONITORING_VIEWER` | Métadonnées et détection |
| `GET` | `/api/v1/ingestion/notifications/{id}/payload` | `RAW_PAYLOAD_READER` | Payload conservé (audité, motif requis si `ENCRYPTED_RAW`) |
| `GET` | `/api/v1/ingestion/rejections` | `MONITORING_VIEWER` | Registre de rejets |

### 14.3 Formats, parseurs, quarantaine et replay

| Méthode | Route | Rôle min. | Fonction |
|---|---|---|---|
| `GET` | `/api/v1/monitoring/parsers` | `MONITORING_VIEWER` | Lister les parseurs et statuts |
| `POST` | `/api/v1/monitoring/parsers` | `PARSER_ADMIN` | Créer un mapping déclaratif en `DRAFT` |
| `GET` | `/api/v1/monitoring/parsers/{id}` | `MONITORING_VIEWER` | Parseur et versions |
| `POST` | `/api/v1/monitoring/parsers/test` | `MONITORING_OPERATOR` | Tester un parseur sur un exemple |
| `GET` | `/api/v1/monitoring/parsers/{id}/shadow-report` | `MONITORING_VIEWER` | Écarts `SHADOW` vs actif |
| `POST` | `/api/v1/monitoring/parsers/{id}/transition` | `PARSER_ADMIN` | `SHADOW`, `ACTIVE`, `RETIRED` (audité) |
| `GET` | `/api/v1/monitoring/formats/unknown` | `MONITORING_VIEWER` | Groupes d'inconnus par `structure_hash` |
| `POST` | `/api/v1/monitoring/formats/unknown/{structureHash}/propose-mapping` | `PARSER_ADMIN` | Proposition IA en `DRAFT` (§19) |
| `GET` | `/api/v1/monitoring/quarantine` | `MONITORING_VIEWER` | Lister la quarantaine |
| `GET` | `/api/v1/monitoring/quarantine/{id}` | `MONITORING_VIEWER` | Détail d'un élément (extrait structurel) |
| `POST` | `/api/v1/monitoring/quarantine/{id}/dismiss` | `MONITORING_OPERATOR` | Clore avec motif audité |
| `POST` | `/api/v1/monitoring/replay-jobs` | `MONITORING_OPERATOR` | Lancer un replay (`DRY_RUN`/`APPLY`) |
| `GET` | `/api/v1/monitoring/replay-jobs/{jobId}` | `MONITORING_VIEWER` | Avancement |
| `POST` | `/api/v1/monitoring/replay-jobs/{jobId}/cancel` | `MONITORING_OPERATOR` | Annuler |

### 14.4 Alertes, événements et santé AMIS

| Méthode | Route | Rôle min. | Fonction |
|---|---|---|---|
| `GET` | `/api/v1/monitoring/alerts` | `MONITORING_VIEWER` | Rechercher les `AlertInstance` |
| `GET` | `/api/v1/monitoring/alerts/{id}` | `MONITORING_VIEWER` | Instance et état de réconciliation |
| `GET` | `/api/v1/monitoring/alerts/{id}/history` | `MONITORING_VIEWER` | Historique des transitions |
| `GET` | `/api/v1/monitoring/events` | `MONITORING_VIEWER` | Rechercher les `AlertEvent` |
| `GET` | `/api/v1/monitoring/health` | `MONITORING_VIEWER` | Synthèse AMIS (sources, files, quarantaine, lag outbox) |

### 14.5 Façade ENF multi-Prometheus (consommée par Argos Supervisor)

Cette façade remplace le `PrometheusClient` mono-source de Supervisor (phase B). Elle n'accepte **aucun PromQL libre** : seul le vocabulaire fermé `RequirementQuery` est reçu, traduit par AMIS en PromQL validé.

| Méthode | Route | Rôle min. | Fonction |
|---|---|---|---|
| `POST` | `/api/v1/monitoring/requirements/evaluate` | `MONITORING_SERVICE` (compte technique Supervisor) | Évaluer une ou plusieurs `RequirementQuery` sur une source (ou `sourceKey` + `environment`) |

Réponse type par requête :

```json
{
  "requirementQueryId": "enf-consumer-lag-001",
  "sourceKey": "prometheus-prod-paris",
  "outcome": "MEASURED",
  "value": 1250.0,
  "measuredAt": "2026-12-27T05:00:30Z",
  "truncated": false,
  "warnings": []
}
```

`outcome` ∈ `MEASURED`, `NO_DATA` (série absente, `NaN`, `±Inf`), `SOURCE_UNAVAILABLE`, `TRUNCATED`, `REJECTED_BY_GUARD`. Seul `MEASURED` peut servir de preuve de conformité ; tout autre `outcome` signifie « non vérifiable », jamais « conforme ».

---

## 15. Sécurité et gouvernance

- **Webhooks entrants :** TLS 1.2+ (1.3 recommandé), secret par endpoint avec **double clé de rotation**, mTLS ou OIDC, rate-limit, anti *zip bomb*, profondeur JSON bornée, en-têtes sensibles (`Authorization`, `Cookie`, `X-Api-Key`) jamais journalisés.
- **Rotation de secret :** `rotate-secret` génère une clé secondaire ; les deux sont valides pendant la fenêtre de rotation (défaut `7 j`) ; la clôture révoque l'ancienne et est auditée ; une clé secondaire non utilisée à la clôture déclenche un avertissement (émetteur non migré).
- **Prometheus sortant :** TLS vérifié, `Redirect.NEVER`, validation IP anti-SSRF / DNS rebinding, secrets externalisés, garde-fous PromQL.
- **Données externes & IA :** tout texte externe transmis à Supervisor ou à un agent IA est encapsulé comme donnée non fiable (`<tool_result trust="untrusted">`), échappé dans Argos Portal (CSP stricte sans script inline), et ne peut **jamais** autoriser d'action opérationnelle.
- **RBAC (moindre privilège, nomenclature unique) :**
  - `MONITORING_VIEWER` : consultation des métadonnées, alertes, santé (sans brut).
  - `MONITORING_OPERATOR` : tests de connexion, PromQL de diagnostic, test de parseur, replay, clôture de quarantaine.
  - `MONITORING_ADMIN` : CRUD des sources et endpoints, rotation de secret.
  - `PARSER_ADMIN` : création et promotion `SHADOW`/`ACTIVE`/`RETIRED`.
  - `RAW_PAYLOAD_READER` : lecture auditée du brut.
  - `AUDITOR` : lecture et vérification de la chaîne d'audit.
  - `INGESTION` : rôle technique limité à `POST /api/v1/ingestion/webhooks/{endpointId}`.
  - `MONITORING_SERVICE` : compte technique d'Argos Supervisor, limité à la façade ENF (§14.5) et à la lecture des alertes.
- **Séparation des tâches :** la promotion d'un parseur en `ACTIVE` ne peut pas être effectuée par l'auteur du mapping (principe des quatre yeux), sauf dérogation configurée et auditée.
- **Audit chaîné :** chaque action d'administration, lecture de brut, transition de parseur, replay et rotation est consignée (`actor`, `tenant`, `motif`, empreinte du maillon précédent).

---

## 16. Observabilité et objectifs de service (SLO indicatifs)

### 16.1 Métriques Micrometer / Prometheus

Labels autorisés : `tenant_id` *(borné, activable ; désactivé au-delà de `100` tenants)*, `source_key`, `source_type`, `environment`, `format`, `parser_id`, `outcome`, `reason`, `http_status`. **Rappel :** `source_key` n'est unique que par tenant ; sans `tenant_id`, deux tenants portant la même `source_key` fusionneraient leurs séries. **Interdiction absolue** de `fingerprint`, `notificationId`, `alertname` libre ou URL en label.

```text
argos_amis_webhook_requests_total{tenant_id,source_key,http_status}
argos_amis_webhook_rejected_total{tenant_id,source_key,reason}
argos_amis_webhook_truncated_alerts_total{tenant_id,source_key}
argos_amis_webhook_overflow_alerts_total{tenant_id,source_key}
argos_amis_payload_persist_duration_seconds{source_key}
argos_amis_payloads_pending{source_type}
argos_amis_payloads_quarantined{tenant_id,source_key,reason}
argos_amis_parser_executions_total{parser_id,mode,outcome}   # mode: active | shadow
argos_amis_processing_duration_seconds{parser_id}
argos_amis_reconciliation_mismatches_total{tenant_id,source_key,kind}
argos_amis_replay_items_total{mode,outcome}
argos_amis_prometheus_requests_total{tenant_id,source_key,endpoint,outcome}
argos_amis_prometheus_request_duration_seconds{source_key,endpoint}
argos_amis_source_health{tenant_id,source_key,state}          # jeu d'états : 1 pour l'état courant, 0 sinon
argos_amis_outbox_pending{shard}
argos_amis_outbox_oldest_age_seconds
argos_amis_event_publish_failures_total{transport}
argos_amis_instance_seq_gaps_total{tenant_id}
```

> La v2 encodait l'état de santé en valeurs `1 / 0.5 / 0` ; le jeu d'états (`state` en label) est préféré car il se requête et s'alerte sans convention implicite.

### 16.2 SLO indicatifs et seuils d'alerte de départ

| Indicateur | Objectif cible | Alerte suggérée |
|---|---|---|
| Latence ingestion (`POST webhook` → `202`) | `p95 < 100 ms`, `p99 < 300 ms` | `p95 > 500 ms` sur 5 min |
| Âge du plus vieil `outbox_event` en attente | `< 10 s` | `> 60 s` (warning), `> 300 s` (critical) |
| Taux de `5xx` sur webhooks | `0 %` | `> 0` sur 2 min |
| Expiration *Watchdog* | `0` | Immédiat après `2 × watchdog_repeat_interval + 2 min` |
| Croissance quarantaine `UNKNOWN_FORMAT` | `0` sur sources stables | `> 10 / 15 min` |
| Trous de `instanceSeq` côté consommateur | `0` | `> 0` sur 10 min |
| Divergence `canonical_key` Push/Pull | `0` | `> 0` persistant (profil `external_labels` à corriger) |

### 16.3 Logs et traces OpenTelemetry

Logs JSON structurés avec `traceId`, `spanId`, `correlationId`, `tenantId`, `sourceKey`, `notificationId`, `parserId`, `parserVersion`, `errorCode`. **Jamais** le payload complet par défaut. Propagation W3C Trace Context (`traceparent`) vers l'outbox et Argos Supervisor.

---

## 17. Résilience, disponibilité et modes dégradés

- **Kubernetes :** `>= 2` réplicas API, workers réplicables, sondes `/actuator/health/liveness` (processus vivant uniquement) et `/actuator/health/readiness` (PostgreSQL + stockage requis joignables), arrêt gracieux avec drainage et libération des baux.
- **Matrice des pannes :**

| Défaillance | Comportement garanti |
|---|---|
| Prometheus indisponible | `source_health` `DOWN`, disjoncteur ouvert, **aucune** résolution implicite |
| API Alertmanager `/api/v2` indisponible | `suppression = UNKNOWN`, aucune alerte Pull-only n'ouvre d'investigation automatique |
| Alertmanager ne joint plus AMIS | Réessai émetteur ; détection par expiration *Watchdog* |
| PostgreSQL indisponible | Webhook `503`, readiness `DOWN`, aucun `2xx` trompeur |
| Kafka / Supervisor indisponible | `outbox_event` retient ; `argos_amis_outbox_oldest_age_seconds` alerte |
| Parseur en erreur / ambigu | Quarantaine unitaire, autres alertes du lot non impactées |
| Worker tué brutalement | Reprise après expiration du bail `leased_until` |
| Stockage objet S3 indisponible (si requis) | Webhook `503` tant que la conservation requise n'est pas assurée |
| Tempête d'alertes (> débit nominal) | `429` côté ingestion par tenant ; la file outbox absorbe ; le cooldown anti-tempête de Supervisor protège les appels LLM |

- **Sauvegarde/restauration :** sauvegarde PostgreSQL (PITR) du schéma AMIS ; objectif indicatif RPO `<= 5 min`, RTO `<= 1 h` ; après restauration, les alertes actives sont recalculées par un cycle de collecte Pull et par les répétitions Alertmanager (`repeat_interval`).

---

## 18. Interface dans Argos Portal

1. **Sources de supervision :** liste multi-tenant, type, environnement, état de santé, dernier *watchdog*, lien Prometheus ↔ Alertmanager.
2. **Détail source :** configuration non sensible, rotation de secret (primaire/secondaire), test de connexion, historique de santé.
3. **Réceptions webhook et rejets :** date, source, taille, `truncatedBySender`, `overflow`, format détecté, statut.
4. **Formats inconnus :** regroupement par `structure_hash`, volume, extrait structurel expurgé (clés/types uniquement), bouton « Proposer mapping (brouillon) ».
5. **Parseurs & Shadow :** cycle `DRAFT -> TESTED -> SHADOW -> ACTIVE`, rapport d'écarts, banc de test, rollback.
6. **Quarantaine & Replay :** filtrage par motif, création `DRY_RUN`/`APPLY`, progression, annulation.
7. **Alertes actives & Réconciliation :** statut canonique, indicateur Push/Pull, `suppression`, sévérité, lien vers l'investigation Supervisor.
8. **Santé AMIS :** lag outbox, trous de séquence, taux de rejet, disponibilité des sources.

---

## 19. Découverte assistée par IA des formats inconnus (gouvernée)

Fonction opt-in (hors socle V1), alignée sur la gouvernance d'autonomie d'Argos Supervisor (niveaux N0–N3 ; **à rattacher explicitement au document de gouvernance de Supervisor** — la v2 renvoyait à un sigle non défini) :

1. Regrouper les `UNKNOWN_JSON` par `structure_hash`.
2. Produire un **échantillon structurel anonymisé et expurgé** (valeurs sensibles masquées, aucun secret, encapsulé `<tool_result trust="untrusted">`) ; le nombre d'échantillons transmis au modèle est borné.
3. Demander au modèle un **mapping déclaratif** (JSON Pointer + transformations liste blanche, jamais de code) avec cas de tests attendus.
4. Enregistrer en **`DRAFT`** avec provenance `(provider, model, structure_hash)`.
5. Exécuter les tests déterministes sur les exemples historiques (`DRAFT -> TESTED`).
6. Activer en **`SHADOW`** après revue `PARSER_ADMIN`, puis **`ACTIVE`** uniquement sur validation humaine explicite (principe des quatre yeux), réversible par rollback.

Les appels au modèle respectent les quotas par tenant et sont tracés dans l'audit chaîné.

---

## 20. Stratégie de tests et critères d'acceptation

### 20.1 Tests unitaires et propriétés

- Alertmanager v4 standard, multi-alertes, `truncatedAlerts > 0`, dépassement `max_alerts_per_payload` (`overflow`), `endsAt: "0001-01-01T00:00:00Z"` → `null`, horloge décalée.
- Déduplication avec `ignored_labels` et `external_labels` (clé Push = clé Pull), garde **hors séquence**, nouveau cycle légitime, **propriété :** deux exécutions sur la même suite d'événements en ordre quelconque convergent vers le même état final.
- Réconciliation (tous les cas du §5.5, `pending`, `NaN`/`+Inf`/`-Inf`, `suppression`).
- Ambiguïté entre parseurs, sévérité inconnue → `UNKNOWN`, DSL (rejet de toute expression hors liste blanche, test ReDoS avec RE2/J), validateur PromQL (cas `{__name__=~".+"}`, regex non ancrées, injection de `enforced_label_matchers`).
- Contrainte `stale_after >= 2 × expected_repeat_interval` et validations de configuration.

### 20.2 Tests d'intégration (Testcontainers PostgreSQL + WireMock / stub Prometheus & Alertmanager)

- Authentification (clé primaire, clé secondaire en rotation, token invalide, source désactivée → même réponse `401`, `Content-Type` invalide `415`).
- Persistance atomique avant `202`, panne PostgreSQL → `503`, échec S3 avant commit → pas d'`202` et GC de l'orphelin.
- Concurrence multi-workers (bail de shard, `SKIP LOCKED`), reprise après expiration de bail, **garde `instanceSeq` côté consommateur** avec événements livrés dans le désordre.
- Outbox transactionnelle (PostgreSQL seul et Kafka) + idempotence consommateur.
- Verrou distribué de collecte (2 réplicas ne scrutent pas en double).
- Replay `DRY_RUN` puis `APPLY`, annulation, non-régression de l'état (replay ne rouvre pas une alerte résolue plus récemment).
- RLS : une requête sans `app.tenant_id` ne retourne rien.
- Partitionnement : insertion à cheval sur deux mois, purge de partition.

### 20.3 Tests de sécurité

- Payload surdimensionné (`413`), *zip bomb* gzip (`413`), profondeur JSON > 32 (`400`), toutes ces issues consignées au registre de rejets.
- Masquage `url_query_secret` et secrets dans labels/annotations **avant** persistance et dans les logs.
- SSRF : URL privée/link-local, redirection `302`, DNS rebinding (résolution épinglée).
- Isolation inter-tenant stricte (API **et** SQL via RLS).
- Élévation de privilège (lecture brut sans `RAW_PAYLOAD_READER`, promotion parseur sans `PARSER_ADMIN`, auteur = promoteur refusé).
- Énumération d'endpoints : réponses indiscernables (corps, code, temps de réponse approximatif).

### 20.4 Critères d'acceptation V1 (mesurables)

1. Deux tenants administrent chacun plusieurs sources Prometheus et Alertmanager en isolation complète (API et base).
2. Un webhook Alertmanager v4 valide est persisté avant `202` ; une panne base renvoie `503`.
3. Un lot mixte (alertes valides + 1 sans `alertname`) produit les événements valides et isole l'alerte défectueuse sans bloquer le lot ; un lot de 600 alertes (plafond 500) est accepté (`202`) avec `overflow_count = 100`.
4. `endsAt: "0001-01-01T00:00:00Z"` est normalisé à `null` ; un `firing` retardé n'annule pas une résolution plus récente.
5. Un JSON inconnu est conservé, regroupé par `structure_hash` et consultable sans perte silencieuse ; un rejet pour taille est tracé au registre de rejets.
6. Aucun secret d'URL ni en-tête d'authentification n'apparaît dans les tables, réponses ou logs.
7. Une panne Prometheus ou une absence de série ne clôture aucune alerte active.
8. La disparition du `Watchdog` passe la source en `DEGRADED` puis `DOWN` et émet un `SourceHealthEvent`.
9. Un replay asynchrone retraite la quarantaine de façon idempotente et auditée sans régression d'état.
10. Les `AlertEvent` sont consommés par Argos Supervisor sans doublon d'investigation, y compris sous livraison dupliquée ou désordonnée.
11. Une alerte silencée côté Alertmanager et `firing` côté Prometheus n'ouvre aucune investigation et est affichée avec `suppression = SILENCED`.
12. Avec des `external_labels` déclarés, la même alerte observée en Push et en Pull produit un unique `AlertInstance` (clé identique).

### 20.5 Tests de charge et de robustesse

- Profil du §1.3 : `200` notifications/s en pointe pendant 5 min, `p95 < 100 ms` à l'acquittement, aucune notification perdue, `outbox_oldest_age < 60 s`.
- Chaos : arrêt brutal d'un worker en cours de publication, bascule PostgreSQL, latence S3, coupure réseau Prometheus.

---

## 21. Découpage de réalisation (aligné migration ARGOS)

| Lot | Périmètre | Livrable vérifiable | Dépend de |
|---|---|---|---|
| **Lot 1 — Socle, multi-tenant & réception** | Module Spring Boot 4.2, Flyway, RLS, `Source Registry`, double clé de rotation, webhook `202`, scrubber, `raw_notification`, registre de rejets, métriques & audit chaîné | Ingestion durable sécurisée + tests Testcontainers & sécurité | — |
| **Lot 2 — Parsing, canonique & cycle de vie** | Détecteur, `alertmanager-v4`, parseur générique, `endsAt` zéro Go, déduplication (`ignored_labels`, `external_labels`), anti-désordre, `instanceSeq`, `AlertInstance`, quarantaine unitaire, overflow | Zéro perte ; tests unitaires et propriétés | Lot 1 |
| **Lot 3 — Prometheus Pull & réconciliation** | Connecteur multi-instance anti-SSRF, verrou distribué, garde PromQL (AST), matrice Push/Pull, *Watchdog*, façade ENF (§14.5), lecture optionnelle `/api/v2` Alertmanager | Collecte multi-Prometheus fiable + réconciliation vérifiée | Lot 2 |
| **Lot 4 — Industrialisation & Replay** | Outbox shardée + baux, adaptateur Kafka opt-in, partitionnement, replay asynchrone, DSL + `SHADOW` (RE2/J), durcissement K8s, tests de charge | Haute disponibilité multi-réplicas, replay audité, SLO tenus | Lot 2 (parallélisable avec 3) |
| **Lot 5 — Intégration Supervisor, Portal & IA** | Adaptateur `AlertIntake`, bascule `RequirementService`, écrans Portal, assistance IA `DRAFT -> TESTED -> SHADOW -> ACTIVE` | Chaîne bout en bout ARGOS opérationnelle | Lots 3–4 |

*Aucune estimation de charge n'est donnée : elle dépend de la taille d'équipe et du niveau de réutilisation de `Kex-anHarness` ; à produire lors du découpage en tickets.*

---

## 22. Registre des risques

| Risque | Impact | Mitigation |
|---|---|---|
| Divergence de `canonical_key` Push/Pull (labels externes, relabeling) | Doublons ou réconciliation inopérante | Profil `external_labels` par source, métrique `key_divergence`, test d'acceptation 12 |
| Perte de notifications par `4xx` renvoyé à Alertmanager | Alertes jamais traitées | `4xx` réservés aux cas non récupérables, overflow accepté en `202`, registre de rejets, recommandation `max_alerts` |
| Livraison hors ordre en mode PostgreSQL | Transitions appliquées à l'envers côté Supervisor | `instanceSeq` + garde consommateur ; Kafka pour ordre strict |
| Faux positifs sur alertes silencées | Investigations inutiles, coût LLM | `suppression` + lecture API Alertmanager, pas d'investigation par défaut |
| Charge de revue des parseurs IA | Goulot d'étranglement | Regroupement par `structure_hash`, critères de promotion `SHADOW` automatisés |
| Dérive de rétention vs besoin de replay/quarantaine | Replay impossible | Épinglage des payloads référencés (§11.3) |
| Prometheus partagé entre tenants | Fuite inter-tenant par PromQL | `enforced_label_matchers` obligatoires, validateur AST, refus si absents sur source partagée |
| Données personnelles dans labels | Non-conformité RGPD | Revue DPO, minimisation, purge par tenant |

---

## 23. Registre des points à vérifier

| # | Point | Où |
|---|---|---|
| 1 | Disponibilité de Spring Boot 4.2 et Resilience4j 2.4 à la date de gel | En-tête |
| 2 | Comportement de réessai d'Alertmanager sur `429` | §6.3 |
| 3 | Présence des `external_labels` dans `/api/v1/alerts` selon la version de Prometheus | §5.5 |
| 4 | Forme exacte du modèle d'audit chaîné de Supervisor (réutilisation du schéma vs copie) | §11.1 |
| 5 | Document de gouvernance d'autonomie de Supervisor à référencer au §19 | §19 |
| 6 | Valeurs de dimensionnement du §1.3 | §1.3 |
| 7 | Rétentions et traitement RGPD avec le DPO | §11.3 |

### Points vérifiés dans `Kex-anHarness` (au 27 décembre 2026)

- **#1 (Socle) :** confirmé dans `pom.xml` — Spring Boot `4.2.1`, Spring AI `2.1.1`, Resilience4j `2.4.0`, Springdoc `3.3.0`. Note d'implémentation : `Kex-anHarness` injecte actuellement le bean Jackson 2 (`com.fasterxml.jackson.databind.ObjectMapper`, BOM `2.21.7`) en parallèle de Jackson 3 (`3.1.7`).
- **#4 (Audit chaîné) :** `V11__audit_chain.sql` (`seq`, `previous_hash`, `entry_hash` SHA-256). AMIS implémente le même schéma chaîné isolé sur ses propres tables `amis_*` (compatible H2 en test via `FlywayTestSchema` et PostgreSQL sous `shared-memory`).
- **#5 (Gouvernance IA) :** rattaché à [`GUIDE-COMPLET-AGENT.md`](GUIDE-COMPLET-AGENT.md) (§5–§6), [`HARNESS-CONTEXT.md`](HARNESS-CONTEXT.md) et [`harness-sim.json`](harness-sim.json).
- **ADR-AMIS-01 à 03 (validés) :** module dédié dans `Kex-anHarness` (`com.kex.agent.amis`, `kex.agent.amis.enabled=false` par défaut, zéro cycle de paquets), `SCRUBBED_BEFORE_STORE` par défaut (`ENCRYPTED_RAW` opt-in forensique), `webhook_endpoint_id` opaque globalement unique sur `POST /api/v1/ingestion/webhooks/{endpointId}`.

---

## 24. Synthèse des évolutions v2.0 → v3.0

| Axe | État en v2.0 | Correction / Complément en v3.0 |
|---|---|---|
| Perte de notifications | `413` renvoyé pour trop d'alertes, ce qui fait abandonner l'envoi par Alertmanager et contredit le principe « pas de perte silencieuse » | Overflow accepté en `202` (`overflow_count`), **registre de rejets** sans corps pour les vrais rejets, recommandation `max_alerts` |
| Réconciliation Push/Pull | `canonical_key` identique « côté Push comme côté Pull » sans tenir compte des `external_labels` ; incohérence `scope_group`/`dedup_scope` | Normalisation des labels externes, terme unique `dedup_scope`, partage automatique entre sources liées, métrique de divergence |
| Alertes supprimées | Une alerte silencée apparaissait comme `FIRING` « non routée » | Champ `suppression`, lecture optionnelle `/api/v2` Alertmanager, pas d'investigation par défaut |
| Ordre des événements | Ordre par clé affirmé en Kafka seulement ; mode PostgreSQL non ordonné et non signalé | `instanceSeq`, outbox shardée, garde consommateur, ordre « au mieux » documenté |
| Outbox | Requête `SKIP LOCKED` sans mécanique de bail | Requête de prélèvement avec bail, publication hors transaction |
| Modèle de source | Prétendu « harmonisé SQL/YAML » mais champs YAML (`maxPayloadBytes`, `maxAlertsPerPayload`, `webhook.*`) absents du modèle ; double sens de `auth_profile_ref` ; `endpoint_id` ambigu | Modèle complété (`external_labels`, `dedup_scope`, `expected_repeat_interval`, `max_*`, `enforced_label_matchers`…), `outbound_auth_profile_ref`, `webhook_endpoint_id` global opaque |
| Cohérence `stale_after` | Défaut `24h` sans lien avec `repeat_interval` | Contrainte `stale_after >= 2 × expected_repeat_interval` |
| Rétention | `raw_notification` (30 j) purgé avant `quarantine_item` (90 j) : payload introuvable au replay | Épinglage des payloads référencés |
| ReDoS | « Moteur linéaire/borné » sans choix de moteur | RE2/J obligatoire, `java.util.regex` interdit |
| PromQL | Garde par règles, implémentation non précisée ; Prometheus partagé non traité | Validation par AST, `enforced_label_matchers` |
| Façade ENF | Citée mais sans contrat d'API | §14.5 avec `outcome` explicite (`MEASURED`/`NO_DATA`/…) |
| Multi-tenant en base | Isolation applicative seule | RLS PostgreSQL |
| PostgreSQL partitionné | Clés primaires incompatibles avec le partitionnement | Clé incluant la colonne de partition + index d'unicité de repli |
| Sécurité | Réponses `401`/`403` distinctes (énumération d'endpoints) | Réponse uniforme, rotation via API dédiée, quatre yeux sur promotion de parseur |
| Rôles | Nomenclature mixte (`VIEWER` / `MONITORING_VIEWER`) | Nomenclature unique + `MONITORING_SERVICE` |
| Métriques | `source_key` non unique inter-tenants ; santé encodée `0/0.5/1` | Label `tenant_id` borné, jeu d'états |
| Contrats | `SourceHealthEvent` cité sans schéma ; exemple `AlertEvent` avec valeurs tronquées | Schéma ajouté, exemple complet, politique de compatibilité `schemaVersion` |
| Dimensionnement & exploitation | Aucune hypothèse de volume, de PRA ni de plan de retour arrière | §1.3, §3.2 (retour arrière), §17 (PITR, RPO/RTO), §20.5 (charge/chaos) |
| Référence non définie | « gouvernance SIM » | Rattachement à rétablir (registre §23) |

---

**Fin du document — ARGOS Supervision (AMIS), spécification technique v3.0.**
