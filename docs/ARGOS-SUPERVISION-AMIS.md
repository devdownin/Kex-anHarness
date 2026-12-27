# ARGOS — Spécification technique de la supervision applicative (AMIS)

> Fait partie de la [suite Argos](https://devdownin.github.io/Argos/) : [Argos Portal](https://github.com/devdownin/Argos) · [Argos Explorer](https://github.com/devdownin/Kafkaexplorer) · **Argos Supervisor** · [Argos Architect](https://github.com/devdownin/myarchitect)

**Fichier :** `docs/ARGOS-SUPERVISION-AMIS.md`
**Version :** 2.0 *(révision et enrichissement de `argos.Supervision.md` v1.0)*
**Statut :** Architecture cible validée pour implémentation progressive dans `Kex-anHarness`
**Socle cible :** Java 21, Spring Boot 4.2 *(socle commun avec Argos Supervisor / Spring Framework 7 / Jackson 3)*, PostgreSQL 16+, Flyway (`V23+`), Resilience4j 2.4, OpenAPI 3.1 / RFC 9457 (`ProblemDetail`), Docker / Kubernetes

> [!IMPORTANT]
> **Alignement suite ARGOS (ADR-08).** Argos Supervisor (`Kex-anHarness`) dispose déjà d'un moteur d'investigation (`InvestigationEngine`, `AlertIntake`), d'une ingestion Alertmanager v4 mono-source (`AlertWebhookController`) et d'une lecture Prometheus mono-source à vocabulaire fermé (`PrometheusClient`, `RequirementService` pour les ENF `data_source: prometheus`). Cette spécification v2 fixe la **frontière exacte** entre AMIS et Argos Supervisor afin d'éviter toute double source de vérité.

### Décisions d'architecture validées (ADR AMIS)

- **ADR-AMIS-01 — Packaging initial modulaire dans `Kex-anHarness` :** AMIS est livré en premier lieu comme module isolé par interfaces au sein d'Argos Supervisor (zéro saut réseau supplémentaire, réutilisation directe d'`ActorIdentity`, `ToolOutputScrubber`, `JdbcCycleLock`, Flyway et de la chaîne d'audit `V11`), tout en restant extractible en service autonome sans casser les contrats.
- **ADR-AMIS-02 — Stockage brut sécurisé par défaut :** `SCRUBBED_BEFORE_STORE` est la politique par défaut (masquage pré-persistance incluant `url_query_secret`) ; `ENCRYPTED_RAW` (chiffrement enveloppe + rôle dédié `RAW_PAYLOAD_READER` + rétention courte 7 j) est un opt-in forensique explicite par source.
- **ADR-AMIS-03 — Route webhook à `{endpointId}` globalement unique :** l'endpoint d'ingestion est `POST /api/v1/ingestion/webhooks/{endpointId}` avec unicité globale de `endpointId` (plus simple à configurer côté Alertmanager ; `tenant_id` est résolu côté serveur à partir de l'endpoint authentifié).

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
| Registre multi-sources Prometheus/Alertmanager, ingestion webhook, parsing, quarantaine, replay | **AMIS** | Le reste d'Argos Supervisor ne maintient pas un registre parallèle de serveurs Prometheus/Alertmanager |
| État d'observation externe d'une alerte (`AlertInstance` : `FIRING`, `RESOLVED`, `STALE`, `UNKNOWN`) et réconciliation Push/Pull | **AMIS** | AMIS n'ouvre ni ne ferme d'investigation métier et ne calcule aucun diagnostic IA |
| Investigations à états, corrélation multi-domaines (Kafka + app + topologie), conformité ENF, décisions N0–N3, mémoire & compétences | **Argos Supervisor** | Supervisor consomme les `AlertEvent` canoniques via `AlertIntake` et interroge Prometheus via la façade AMIS |
| Contrats de supervision & ENF déclarées | **Argos Architect** | AMIS ne modifie jamais les manifestes ni les règles Prometheus |
| Visualisation, administration des sources, quarantaine, replay | **Argos Portal** | L'UI ne stocke aucune logique métier ni aucun secret |

### 1.2 Principes non négociables

1. **Indépendance du cœur :** le cœur ARGOS ne dépend d'aucun format JSON externe.
2. **Isolation multi-tenant stricte :** toute source, notification, alerte, quarantaine et trace porte un `tenant_id` non nul, issu de l'authentification (`ActorIdentity`), jamais d'un champ du payload.
3. **Traçabilité sans perte silencieuse :** un format inconnu ou partiel est persisté, classé et mis en quarantaine ; il n'est jamais silencieusement ignoré.
4. **Durabilité avant acquittement :** un webhook ne reçoit un `2xx` qu'après commit durable (payload + empreinte SHA-256 + entrée de traitement/outbox).
5. **Hygiène des secrets avant persistance :** tout payload est protégé avant stockage durable selon la politique de la source (`SCRUBBED_BEFORE_STORE` par défaut, ou `ENCRYPTED_RAW` chiffré enveloppe pour exigence forensique à rétention courte).
6. **Idempotence et tolérance au désordre :** retransmissions et notifications hors séquence ne créent ni doublon ni résurrection erronée.
7. **Distinction Push / Pull et absence ≠ résolution :** une source indisponible, une collecte partielle ou une absence de série (`NaN`/`+Inf`/vide) ne clôturent jamais une alerte et ne valent jamais `0` ni `OK`.
8. **Données externes non fiables et validation humaine IA :** aucun contenu reçu ne s'exécute ni n'autorise d'action ; toute proposition de mapping IA naît inactive (`DRAFT`), passe en `SHADOW` et exige validation humaine.

---

## 2. Périmètre

### Inclus

- Registre multi-tenant des sources `PROMETHEUS`, `ALERTMANAGER` et `WEBHOOK_GENERIC` (+ liaison optionnelle Prometheus ↔ Alertmanager).
- Connecteur HTTP Prometheus multi-instance (API `/api/v1` en `POST`/`GET`, santé, garde-fous PromQL et compatibilité vocabulaire fermé ENF).
- API de réception des webhooks (Alertmanager v4 et webhooks génériques) avec quotas, décompression bornée et reçu détaillé (`truncatedAlerts`).
- Politique de conservation du brut (`SCRUBBED_BEFORE_STORE` / `ENCRYPTED_RAW`), empreinte SHA-256 et stockage objet S3 optionnel.
- Détecteur structurel déterministe, registre de parseurs versionnés et DSL déclaratif sûr (zéro exécution de code).
- Modèle canonique versionné (`RawNotification`, `AlertEvent`, `AlertInstance`, `SourceHealthEvent`).
- Machine à états complète (`FIRING`, `RESOLVED`, `STALE`, `UNKNOWN`), garde anti-désordre et matrice de réconciliation Push/Pull.
- Transactional Outbox, workers réplicables (`SKIP LOCKED`), verrou distribué de collecte et abstraction bus (PostgreSQL par défaut, Kafka optionnel).
- Quarantaine, jobs de replay asynchrones bornés, API REST OpenAPI / RFC 9457, RBAC, audit chaîné et observabilité + *dead-man's switch* (`Watchdog`).

### Hors périmètre initial

- Provisionnement ou administration de l'infrastructure Prometheus / Alertmanager.
- Création ou modification automatique des règles d'alerte Prometheus.
- Exécution automatique de remédiations (reste sous gouvernance N0–N3 d'Argos Supervisor).
- Activation autonome de parseurs ou mappings proposés par IA.
- Corrélation multi-domaines et diagnostic d'incidents (relèvent d'Argos Supervisor).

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

  subgraph AMIS["AMIS — Monitoring Integration Service (module Kex-anHarness)"]
    REG["Source Registry (multi-tenant)"]
    PC["Prometheus Connector + Garde PromQL"]
    WH["Webhook Ingestion API"]
    SCRUB["Scrubber / Chiffrement enveloppe"]
    RAW["Raw Payload Store (PG / S3)"]
    DET["Format Detector"]
    PR["Parser Registry (Standard + DSL déclaratif)"]
    NORM["Canonical Normalizer + Lifecycle"]
    REC["Push/Pull Reconciler"]
    QUAR["Quarantine & Async Replay"]
    OUT["Transactional Outbox"]
  end

  subgraph ARGOS["Suite ARGOS"]
    SUP["Argos Supervisor (AlertIntake / RequirementService)"]
    EXP["Argos Explorer"]
    ARC["Argos Architect"]
    UI["Argos Portal"]
  end

  P1 --> PC
  PN --> PC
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
| `Source Registry` | Identité multi-tenant, configuration, profils d'auth/TLS, `ignored_labels`, mapping vers le référentiel ARGOS et santé des sources |
| `Prometheus Connector` | Collecte Pull planifiée (verrou distribué), façade ENF (vocabulaire fermé) et requêtes de diagnostic bornées |
| `Webhook Ingestion API` | TLS, authentification (Bearer / OIDC / mTLS / HMAC générique), rate-limit, bornage taille/décompression/profondeur, persistance avant `2xx` |
| `Scrubber / Raw Store` | Calcul SHA-256 brut, masquage pré-persistance (`ToolOutputScrubber` + `url_query_secret`) ou chiffrement enveloppe, stockage PostgreSQL ou S3 |
| `Format Detector` | Classification structurelle déterministe et versionnée, gestion explicite de l'ambiguïté |
| `Parser Registry` | Parseurs Java versionnés + mappings déclaratifs JSON Pointer / regex anti-ReDoS avec cycle `DRAFT -> TESTED -> SHADOW -> ACTIVE` |
| `Canonical Normalizer` | Normalisation sans invention, conversion `endsAt` zéro Go (`0001-01-01T00:00:00Z` → `null`), mapping sévérité et référentiel ARGOS |
| `Lifecycle & Reconciler` | Déduplication par tenant, garde anti-désordre, transitions `FIRING`/`RESOLVED`/`STALE`/`UNKNOWN` et réconciliation Push/Pull |
| `Quarantine & Async Replay` | Stockage structuré des rejets/inconnus/ambigus, regroupement par signature structurelle et jobs de replay asynchrones audités |
| `Transactional Outbox` | Publication atomique vers PostgreSQL worker (défaut) ou Kafka (opt-in) sans double write |

### 3.2 Stratégie de déploiement et chemin de migration depuis l'existant

- **Déploiement initial modulaire (ADR-AMIS-01) :** module dédié dans `Kex-anHarness` (activé par propriété `kex.agent.amis.enabled=false` par défaut, zéro starter JDBC hors profil `shared-memory`), séparé par interfaces Java claires pour permettre une extraction ultérieure en microservice indépendant si la charge l'exige.
- **Zéro dépendance Kafka obligatoire :** une petite installation fonctionne avec PostgreSQL seul (table `outbox_event` lue par workers `SELECT ... FOR UPDATE SKIP LOCKED`). Kafka est un adaptateur activable par profil pour fort débit ou découplage inter-services.
- **Migration sans rupture depuis l'existant d'Argos Supervisor :**
  1. **Phase A (cohabitation) :** AMIS expose `/api/v1/monitoring/**` et `/api/v1/ingestion/**` ; un adaptateur côté Supervisor traduit les `AlertEvent` AMIS vers `AlertIntake.receive` / `AlertIntake.resolved` (réutilisant le cooldown anti-tempête LLM existant).
  2. **Phase B (bascule Prometheus) :** `RequirementService` remplace son mono-`PrometheusClient` par la façade multi-sources AMIS tout en conservant le vocabulaire fermé `RequirementQuery`.
  3. **Phase C (dépréciation) :** `AlertWebhookController` direct sur Supervisor reste disponible pour les déploiements minimalistes sans AMIS, mais les déploiements multi-sources pointent Alertmanager vers AMIS (un seul chemin d'ingestion par source, respect strict de l'ADR-08).

---

## 4. Gestion des sources (multi-tenant)

### 4.1 Types de sources

- `PROMETHEUS` : serveur interrogé en Pull (`/api/v1/...`).
- `ALERTMANAGER` : source Push émettant des webhooks Alertmanager v4 (standard ou étendu).
- `WEBHOOK_GENERIC` : source Push émettant un JSON tiers ou personnalisé, éventuellement signé par HMAC.

Une source `ALERTMANAGER` peut déclarer un `linked_prometheus_source_id` (même `tenant_id`) afin d'activer la réconciliation Push/Pull (§5.5).

### 4.2 Modèle `MonitoringSource` (harmonisé SQL / YAML)

| Champ | Type logique | Contrainte | Description |
|---|---|---|---|
| `id` | `UUID` | PK | Identifiant technique immuable |
| `tenant_id` | `string` | NOT NULL | Locataire propriétaire (issu d'`ActorIdentity`) |
| `source_key` | `string` | UNIQUE (`tenant_id`, `source_key`) | Identifiant métier stable (ex. `prometheus-prod-paris`) |
| `name` | `string` | NOT NULL | Nom lisible |
| `type` | `enum` | NOT NULL | `PROMETHEUS`, `ALERTMANAGER`, `WEBHOOK_GENERIC` |
| `base_url` | `URI` | Nullable (obligatoire si `PROMETHEUS`) | URL de base sans `/api/v1`, validée anti-SSRF |
| `webhook_endpoint_id` | `string` | UNIQUE global (ADR-AMIS-03) | Segment `{endpointId}` si source Push |
| `linked_prometheus_source_id` | `UUID` | FK nullable | Lien vers la source Prometheus pour réconciliation Push/Pull |
| `environment` | `string` | NOT NULL | Environnement observé (`PRODUCTION`, `PREPRODUCTION`, …) |
| `site` | `string` | Nullable | Site, région ou zone |
| `enabled` | `boolean` | NOT NULL, défaut `true` | Activation de la collecte / réception |
| `raw_storage_policy` | `enum` | NOT NULL, défaut `SCRUBBED_BEFORE_STORE` | `SCRUBBED_BEFORE_STORE` ou `ENCRYPTED_RAW` (ADR-AMIS-02) |
| `auth_profile_ref` | `string` | Nullable | Référence logique vers secret externalisé (supporte clé active + clé de rotation) |
| `tls_profile_ref` | `string` | Nullable | Référence vers truststore / certificat mTLS |
| `ignored_labels` | `JSON array` | Défaut `[]` | Labels volatils exclus de la clé de déduplication (ex. `pod_uid`, `replica`) |
| `labels_mapping` | `JSON object` | Défaut `{}` | Mapping vers le référentiel ARGOS (`application`, `cluster`, `topic`, `consumerGroup`, …) |
| `stale_after` | `duration` | Défaut `24h` | Délai sans nouvelle observation avant transition `FIRING -> STALE` |
| `watchdog_alert_name` | `string` | Nullable (ex. `Watchdog`) | Alerte de vie périodique pour détecter une rupture silencieuse Push |
| `created_at` / `updated_at` | `timestamptz` | NOT NULL | Horodatage d'audit |

> [!WARNING]
> **Zéro secret en base en clair.** `auth_profile_ref` et `tls_profile_ref` ne contiennent que des références résolues via Kubernetes Secrets, Vault ou magasin chiffré local ; ils ne sont jamais exposés dans les réponses REST ni les logs.

### 4.3 Exemple de configuration déclarative (aligné sur le modèle)

```yaml
kex:
  agent:
    amis:
      enabled: true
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
          labelsMapping:
            application: [app, service, job]
            cluster: [kafka_cluster, cluster]
            topic: [topic]
            consumerGroup: [consumergroup, consumer_group]

        - tenantId: core-banking
          sourceKey: alertmanager-prod
          type: ALERTMANAGER
          name: Alertmanager Production
          environment: PRODUCTION
          site: PARIS
          enabled: true
          linkedPrometheusSourceKey: prometheus-prod-paris
          rawStoragePolicy: SCRUBBED_BEFORE_STORE
          staleAfter: 12h
          watchdogAlertName: Watchdog
          ignoredLabels: [pod_uid, prometheus_replica]
          webhook:
            endpointId: am-core-prod
            authProfileRef: secret-alertmanager-prod
            maxPayloadBytes: 1048576
            maxAlertsPerPayload: 500
```

### 4.4 Santé des sources et *Dead-Man's Switch* (`Watchdog`)

Chaque source maintient un état `SourceHealth` (`UP`, `DEGRADED`, `DOWN`, `UNKNOWN`) avec : `last_success_at`, `last_failure_at`, `last_latency_ms`, `consecutive_failures`, `error_category` (`DNS`, `TLS`, `AUTH`, `TIMEOUT`, `HTTP_5XX`, `PARSE`, `WATCHDOG_EXPIRED`), et `last_watchdog_at` (pour les sources `ALERTMANAGER`).

- **Règle d'or :** une source `DOWN`, `DEGRADED` ou `UNKNOWN` ne provoque **jamais** la résolution implicite de ses alertes actives.
- **Détection de rupture Push :** lorsqu'un `watchdog_alert_name` est configuré, l'absence de réception au-delà de `2 × repeat_interval + marge` fait basculer la santé de la source Alertmanager en `DEGRADED` puis `DOWN` et émet un événement `SOURCE_HEALTH_CHANGED`.

---

## 5. Connecteur Prometheus — Pull et réconciliation

### 5.1 API HTTP Prometheus prises en charge

Le connecteur privilégie **`POST` (`application/x-www-form-urlencoded`)** pour `/api/v1/query` et `/api/v1/query_range` (évite d'exposer les requêtes PromQL dans les journaux d'accès proxy et contourne les limites de longueur d'URL) et vérifie systématiquement la santé via `/-/ready` et `/api/v1/status/runtimeinfo`.

| Endpoint | Méthode | Usage ARGOS |
|---|---|---|
| `/-/ready` & `/api/v1/status/runtimeinfo` | `GET` | Test de connexion, santé et détection de version |
| `/api/v1/query` | `POST` | Requêtes PromQL instantanées (ENF & diagnostic) |
| `/api/v1/query_range` | `POST` | Historique borné de séries (diagnostic) |
| `/api/v1/alerts` | `GET` | État observé des alertes (`pending` / `firing`) |
| `/api/v1/rules` | `GET` | Règles d'alerte/enregistrement, groupes et dernier état d'évaluation |
| `/api/v1/targets` | `GET` | État des cibles de scrape (`up`, erreurs de scrape) |
| `/api/v1/labels` & `/api/v1/label/{name}/values` | `GET` | Découverte bornée des labels et valeurs |

### 5.2 Sémantique des réponses Prometheus (pièges réels)

- **Enveloppe Prometheus :** vérifier `status == "success"` ; conserver et journaliser `warnings` (ex. requête partielle) sans les taire.
- **Valeurs non finies :** une série absente (`result: []`), `NaN`, `+Inf` ou `-Inf` (graphie Prometheus non standard Java) est traduite en **absence de mesure** (`OptionalDouble.empty()`), **jamais** en `0` ni en preuve de conformité (aligné sur `PrometheusClient` d'Argos Supervisor).
- **Alertes `pending` vs `firing` :** `/api/v1/alerts` renvoie des alertes en état `pending` (clause `for:` non encore expirée) et `firing`. Une alerte `pending` est conservée à titre d'observation, mais **n'est pas** promue en `AlertInstance` `FIRING`.

### 5.3 Modes de collecte et sécurité PromQL

1. **Découverte (planifiée sous verrou distribué) :** règles, targets et métadonnées (ex. toutes les `5m`–`15m`).
2. **Supervision (planifiée sous verrou distribué) :** `/api/v1/alerts` et métriques de conformité ENF (ex. `1m`).
3. **Conformité ENF (façade pour Argos Supervisor) :** **vocabulaire fermé uniquement** (`RequirementQuery`) — aucun PromQL libre ne provient d'un manifeste de dépôt.
4. **Diagnostic ad hoc (Supervisor ou `MONITORING_OPERATOR`) :** garde-fous obligatoires côté serveur :
   - `timeout` PromQL transmis explicitement à Prometheus (ex. `10s`, max `30s`) ;
   - fenêtre maximale pour `query_range` (défaut `24h`, max `7d`) et `step` minimal calculé pour borner à `<= 1 000` points par série ;
   - limite maximale de séries retournées (ex. `maxSeries = 200`, troncature signalée explicitement) et taille maximale de réponse HTTP (ex. `4 MiB`) ;
   - interdiction des sélecteurs sans filtre ou regex globales non ancrées (`{__name__=~".+"}`) ;
   - **aucune exécution de PromQL généré par un LLM sans passage par ce validateur** et sans quotas par locataire.

### 5.4 Résilience et anti-SSRF sortant

- `Redirect.NEVER` sur le client HTTP (bloque les redirections 302 vers `169.254.169.254` ou `127.0.0.1`).
- Validation DNS + filtrage IP (blocage loopback, link-local, métadonnées cloud, sauf allowlist explicite administrateur) au moment de la configuration **et** à la résolution réseau (protection DNS rebinding).
- Disjoncteur Resilience4j isolé par source (`amis-prom-<sourceKey>`), bulkhead de concurrence par source (ex. max 4 appels simultanés), backoff exponentiel avec jitter uniquement sur erreurs transitoires (`timeout`, `502`, `503`, `504`, `429`), jamais sur `400`/`401`/`403`/`422`.

### 5.5 Matrice de réconciliation Push (Alertmanager) / Pull (Prometheus)

Alertmanager fournit un `fingerprint` natif (FNV-1a 64 bits sur les labels triés), alors que `/api/v1/alerts` de Prometheus **n'expose pas de champ `fingerprint`**. Pour les rapprocher, AMIS calcule un **`canonical_key`** déterministe : `SHA-256(tenant_id | scope_group | alertname | sorted(labels \ ignored_labels))` côté Push comme côté Pull.

| État Push (Alertmanager) | État Pull (`/api/v1/alerts`) | Santé Prometheus | État résultant `AlertInstance` | Note d'audit |
|---|---|---|---|---|
| `firing` | `firing` | `UP` | `FIRING` | Confirmé Push + Pull |
| `firing` | `pending` ou absent | `UP` | `FIRING` *(pendant fenêtre de grâce ex. `3m`)*, puis `UNKNOWN` si divergence persistante | Divergence signalée (`reconciliation_mismatch`), jamais résolu sans preuve |
| `firing` | *(indisponible)* | `DOWN` / `DEGRADED` | `FIRING` | Aucune résolution implicite |
| `resolved` | absent ou `pending` | `UP` | `RESOLVED` | Résolution confirmée |
| `resolved` | `firing` | `UP` | `UNKNOWN` *(ou `FIRING` si `startsAt` Pull > `endsAt` Push)* | Conflit temporel explicite, signalé à l'opérateur |
| *(aucun Push)* | `firing` | `UP` | `FIRING` *(origine `PROMETHEUS_PULL`)* | Capture les alertes non routées ou perdues côté Alertmanager |
| `firing` silencieux > `stale_after` | absent | `UP` | `STALE` | Expiré par politique, sans prétendre `RESOLVED` |
| `firing` silencieux > `stale_after` | *(indisponible)* | `DOWN` | `UNKNOWN` | Source HS : impossibilité de statuer |

---

## 6. Réception des webhooks (Alertmanager et génériques)

### 6.1 Endpoint et authentification réaliste (ADR-AMIS-03)

```http
POST /api/v1/ingestion/webhooks/{endpointId}
Content-Type: application/json
Authorization: Bearer <secret>
```

- L'identité (`tenant_id`, `source_id`) provient **exclusivement** de la résolution authentifiée de `{endpointId}` (globalement unique), jamais d'un champ du JSON.
- **Mécanismes supportés :**
  - **Alertmanager natif :** `Authorization: Bearer` (clé dédiée par endpoint, avec **support double clé** pour rotation sans coupure), OAuth2 `client_credentials` (OIDC JWT), ou **mTLS**. *(Alertmanager ne supporte pas la signature HMAC de corps.)*
  - **Webhooks génériques (`WEBHOOK_GENERIC`) :** les mécanismes ci-dessus **plus** signature HMAC-SHA256 optionnelle avec horodatage (`X-Argos-Timestamp`, fenêtre anti-rejeu configurable ex. `±5 min`, comparaison en temps constant).

### 6.2 Chaîne synchrone de réception (cible p95 < 100 ms)

1. Vérifier TLS, authentification (clé active ou clé de rotation en période de grâce) et appartenance `{endpointId}` → source active.
2. Appliquer le limiteur de débit par endpoint/locataire (`429` avec en-tête `Retry-After`).
3. Vérifier `Content-Type` (`application/json` ou `+json`, sinon `415 Unsupported Media Type`).
4. Si `Content-Encoding: gzip`, décompresser avec **plafond strict sur les octets décompressés** (anti *zip bomb*, défaut `1 MiB`, sinon `413`).
5. Lire le corps brut, calculer `sha256_raw` sur les octets exacts reçus.
6. Valider la syntaxe JSON et les contraintes structurelles Jackson (`StreamReadConstraints` : profondeur max `32`, longueur max de chaîne, taille max du document).
7. Contrôler le nombre d'alertes dans le lot (`maxAlertsPerPayload`, défaut `500` ; au-delà → `413`).
8. Appliquer la politique de stockage brut (`SCRUBBED_BEFORE_STORE` via `ToolOutputScrubber` incluant `url_query_secret`, ou `ENCRYPTED_RAW`).
9. **Dans une transaction PostgreSQL unique** : insérer `raw_notification` (avec `status = RECEIVED`, `truncated_by_sender` si présent) et marquer disponible pour les workers.
10. Retourner **`202 Accepted`** (corps JSON avec `notificationId`, `receivedAt`, `truncatedBySender`) **uniquement après commit durable**.

### 6.3 Sémantique des réponses HTTP (compatible avec les réessais Alertmanager)

Alertmanager considère tout `2xx` comme un succès définitif, ne réessaie pas les `4xx` (hors `429`), et réessaie les `5xx`. En conséquence :

| Situation | Code HTTP | Effet attendu côté émetteur |
|---|---|---|
| Lot syntaxiquement valide, durablement persisté | **`202 Accepted`** | Succès confirmé ; traitement asynchrone (y compris si le format est inconnu → quarantaine) |
| En-têtes manquants / token ou mTLS invalide | `401 Unauthorized` | Rejet et audit sécurité |
| Endpoint inconnu / source désactivée / hors périmètre | `403 Forbidden` | Rejet et audit sécurité |
| `Content-Type` non JSON | `415 Unsupported Media Type` | Rejet immédiat |
| Taille brute/décompressée ou `maxAlertsPerPayload` dépassé | `413 Content Too Large` | Rejet explicite avec plafond attendu |
| JSON syntaxiquement corrompu ou profondeur > 32 | `400 Bad Request` (`ProblemDetail`) | Rejet contrôlé + compteur métrique (pas de boucle infinie) |
| Débit dépassé | `429 Too Many Requests` | Réessai émetteur selon `Retry-After` |
| PostgreSQL ou stockage objet requis indisponible | `503 Service Unavailable` | **Aucun acquittement trompeur** ; l'émetteur réessaie |

> [!NOTE]
> **Lot partiellement défectueux.** Dans un lot Alertmanager v4 de 20 alertes contenant 1 alerte sans `alertname`, les 19 alertes valides sont normalisées et la 20e est mise en quarantaine unitaire. Le lot entier **n'est jamais** rejeté en `400`/`500`, ce qui empêcherait Alertmanager de progresser.

### 6.4 Gestion explicite de `truncatedAlerts`

Si le payload Alertmanager contient `truncatedAlerts > 0`, AMIS :
- enregistre `truncated_by_sender` dans `raw_notification` et le propage dans `AlertEvent.provenance` ;
- incrémente `argos_amis_webhook_truncated_alerts_total{source_key}` ;
- émet un avertissement explicite vers Supervisor (un lot tronqué ne prouve jamais une vue complète).

---

## 7. Détection des formats JSON

### 7.1 Pipeline en 5 étapes isolées

1. **Validation syntaxique & bornes structurelles** (synchrone à l'ingestion).
2. **Détection de famille de format** (déterministe, sans appel LLM).
3. **Validation de schéma** (JSON Schema 2020-12 ou contrat du parseur).
4. **Extraction unitaire** (une notification → `0..N` alertes extraites + erreurs unitaires éventuelles).
5. **Normalisation canonique** (sévérité, dates, référentiel ARGOS, provenance).

### 7.2 Classification des formats

| Format | Signification | Suite du traitement |
|---|---|---|
| `PROMETHEUS_ALERTMANAGER_V4` | Webhook Alertmanager v4 standard (`version == "4"`, `alerts[]`, `receiver`, `status`) | Parseur `alertmanager-v4` |
| `PROMETHEUS_ALERTMANAGER_CUSTOM` | Structure Alertmanager v4 avec extensions/surcharges reconnues | Parseur custom associé à la source ou `alertmanager-v4` + `extensions` |
| `PROMETHEUS_API_ALERTS` | Réponse de `/api/v1/alerts` (`status`, `data.alerts[]`) | Parseur `prometheus-api-alerts` |
| `CUSTOM_DECLARED_FORMAT` | Format non-Alertmanager reconnu par un mapping déclaratif validé | Parseur déclaratif associé |
| `GENERIC_ALERT_JSON` | Structure générique exploitable sans ambiguïté | Parseur générique prudent |
| `PARTIALLY_RECOGNIZED` | Une partie des alertes/champs est exploitable, le reste est incertain | Émission des alertes sûres + quarantaine des éléments incertains |
| `UNKNOWN_JSON` | JSON valide, aucune correspondance sûre | Quarantaine + calcul d'une **signature structurelle** (regroupement) |
| `INVALID_JSON` | JSON syntaxiquement invalide (rejeté à l'entrée en `400`) | Compteur & log technique expurgé |

### 7.3 Signature structurelle pour regroupement des inconnus

Pour tout payload `UNKNOWN_JSON`, AMIS calcule un `structure_hash` (SHA-256 de l'arbre des chemins de clés et de leurs types JSON, **sans aucune valeur**). Cela permet de regrouper instantanément 10 000 notifications inconnues issues d'un même outil tiers en **un seul groupe de format** dans la console et pour l'assistance IA (§19).

---

## 8. Registre de parseurs extensible et DSL déclaratif sûr

### 8.1 Contrat Java

```java
public interface AlertPayloadParser {
    String parserId();
    String parserVersion();
    int priority(); // Ordre déterministe explicite
    ParserSupportResult supports(JsonNode payload, SourceContext source);
    ParseResult parse(JsonNode payload, ParseContext context);
}
```

`ParseResult` distingue clairement : `List<ExtractedAlert> extracted`, `List<RejectedItem> rejectedItems` (quarantaine unitaire), `List<String> warnings`, et `ParseStatus` (`SUCCESS`, `PARTIAL`, `FAILED`).

### 8.2 Ordre de résolution déterministe

1. Parseur explicitement épinglé sur la source (`pinned_parser_id` + version).
2. Parseurs natifs spécifiques versionnés (`alertmanager-v4`, `prometheus-api-alerts`).
3. Mappings déclaratifs personnalisés actifs (`ACTIVE`) rattachés à la source ou au profil.
4. Parseur générique prudent (n'interprète que des champs non ambigus).
5. **Ambiguïté** : si deux parseurs de même priorité retournent une compatibilité équivalente, le payload passe en quarantaine (`AMBIGUOUS_PARSER`) — jamais de choix arbitraire.

### 8.3 DSL déclaratif pour formats personnalisés (zéro exécution de code)

Tout mapping personnalisé (humain ou proposé par IA) repose sur une spécification JSON/YAML déclarative validée par schéma :

- **Extraction :** JSON Pointer (RFC 6901) ou sous-ensemble JSONPath strictement en lecture (pas de filtres de script, pas de SpEL, pas de Groovy/JS).
- **Transformations autorisées :** liste blanche fermée (`trim`, `lowercase`, `uppercase`, `iso8601_parse`, `epoch_ms_parse`, `map_lookup`, `coalesce`, `regex_extract` avec moteur linéaire/borné anti-ReDoS et timeout strict).
- **Cycle de vie gouverné d'un parseur personnalisé :**

```mermaid
stateDiagram-v2
  [*] --> DRAFT: création humaine ou proposition IA
  DRAFT --> TESTED: validation schéma + jeu d'exemples
  TESTED --> SHADOW: activation observation seule (ADMIN)
  SHADOW --> ACTIVE: promotion après zéro régression (PARSER_ADMIN)
  ACTIVE --> DEPRECATED: nouvelle version active
  SHADOW --> DRAFT: ajustement requis
  ACTIVE --> RETIRED: retrait / rollback audité
```

- En mode **`SHADOW`**, le parseur tourne en parallèle sur les payloads réels, enregistre ses métriques et écarts sans jamais publier d'`AlertEvent` vers Argos Supervisor.

---

## 9. Modèle canonique ARGOS

### 9.1 Concepts fondamentaux

- `RawNotification` : message HTTP reçu, empreinte `sha256_raw`, métadonnées de transport expurgées.
- `AlertEvent` : événement canonique immuable d'observation ou de transition.
- `AlertInstance` : état courant et cycle de vie d'une alerte suivie par `(tenant_id, canonical_key)`.
- `SourceHealthEvent` : événement de changement de santé d'une source (`UP`, `DEGRADED`, `DOWN`, `UNKNOWN`).

### 9.2 Contrat `AlertEvent` (v2.0, cohérent et complet)

`eventType` autorisés : `ALERT_FIRING`, `ALERT_UPDATED`, `ALERT_RESOLVED`, `ALERT_STALE`, `ALERT_UNKNOWN`.

```json
{
  "eventId": "01945f2c-9a1b-7c3d-8e4f-1234567890ab",
  "schemaVersion": "2.0",
  "eventType": "ALERT_FIRING",
  "tenantId": "core-banking",
  "occurredAt": "2026-12-27T05:00:00Z",
  "receivedAt": "2026-12-27T05:00:03Z",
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
    "canonicalKey": "sha256:9f86d081884c7d659a2feaa0c55ad015...",
    "cycleId": "cyc-20261227T050000Z-01",
    "fingerprint": "abc123def456",
    "groupKey": "{}:{alertname=\"KafkaConsumerLag\"}",
    "name": "KafkaConsumerLag",
    "status": "FIRING",
    "severityRaw": "warning",
    "severityNormalized": "WARNING",
    "severityMappingId": "default-severity-v1",
    "startsAt": "2026-12-27T05:00:00Z",
    "endsAt": null,
    "generatorUrl": "https://prometheus-paris.internal/graph?g0.expr=..."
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
  "labels": {},
  "annotations": {},
  "provenance": {
    "rawNotificationId": "01945f2c-9a10-7000-8000-000000000001",
    "rawSha256": "e3b0c44298fc1c149afbf4c8996fb924...",
    "truncatedBySender": 0,
    "scrubbedFields": ["alert.generatorUrl"],
    "parserId": "alertmanager-v4",
    "parserVersion": "2.0.0",
    "normalizerVersion": "2.0.0",
    "origin": "ALERTMANAGER_PUSH"
  },
  "extensions": {}
}
```

### 9.3 Règles de normalisation critiques

- **Date zéro Go (`endsAt`) :** Alertmanager sérialise une absence de fin comme `"0001-01-01T00:00:00Z"`. Toute date `<= 1970-01-01T00:00:00Z` est normalisée à `null` (jamais conservée comme date de fin réelle).
- **Sévérité :** valeurs normalisées `CRITICAL`, `HIGH`, `WARNING`, `INFO`, `UNKNOWN`. Une valeur absente ou inconnue devient **`UNKNOWN`**, jamais `INFO`. `severityRaw` et `severityMappingId` sont toujours conservés.
- **Horodatages :** `occurredAt` provient de `startsAt` (ou `endsAt` si `RESOLVED`) ; si absent ou futur au-delà d'une dérive d'horloge tolérée (`+5 min`), un avertissement `CLOCK_SKEW` est ajouté et `receivedAt` sert de repli pour le tri technique.
- **Référentiel ARGOS :** le champ `resource.mappingConfidence` distingue `EXACT` (règle univoque), `AMBIGUOUS` (plusieurs candidats — aucun lien forcé) et `UNMAPPED` (labels conservés bruts).
- **Masquage URL :** les paramètres sensibles de `generatorUrl` / `externalUrl` (`token=`, `sig=`, `password=`, `api_key=`, `X-Amz-Signature=`) sont masqués par `ToolOutputScrubber` (`url_query_secret`) avant persistance et émission.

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
  RESOLVED --> FIRING: nouveau cycle (startsAt > last_ends_at)
```

### 10.2 Règles de déduplication et anti-désordre (*out-of-order*)

- **Identité logique d'instance :** `(tenant_id, canonical_key)` où `canonical_key = SHA-256(tenant_id | dedup_scope | alertname | sorted(labels \ ignored_labels))`.
  - Par défaut, `dedup_scope = source_key`. Si deux Alertmanager HA envoient les mêmes alertes, un administrateur peut leur attribuer le même `dedup_scope` (ex. `prod-paris-ha`) pour fusionner leurs répétitions.
- **Identité de cycle (`cycle_id`) :** nouvel identifiant généré lors d'une transition `[*] -> FIRING` ou `RESOLVED -> FIRING`.
- **Garde anti-désordre :**
  - Si l'instance est `RESOLVED` avec `last_ends_at = T2`, et qu'une notification `firing` retardée arrive avec `startsAt <= T2` (sans preuve de nouveau cycle), elle est enregistrée comme événement tardif (`LATE_DUPLICATE`) et **ne rouvre pas** l'instance.
  - Si deux événements `firing` arrivent pour le même cycle, les annotations/labels ne sont mis à jour que si l'événement entrant est plus récent (`occurredAt >= last_occurred_at`).

---

## 11. Persistance et schéma logique

### 11.1 Tables PostgreSQL (migrations Flyway `V23+` sous `shared-memory`)

| Table | Rôle | Contraintes / Index clés |
|---|---|---|
| `amis_monitoring_source` | Registre multi-tenant des sources | `UNIQUE (tenant_id, source_key)`, `UNIQUE (webhook_endpoint_id)` |
| `amis_source_health` | État courant de santé et *watchdog* | PK `source_id` |
| `amis_raw_notification` | Payload brut/masqué/chiffré + métadonnées | PK `id`, `INDEX (tenant_id, source_id, received_at DESC)`, `INDEX (sha256_raw)` |
| `amis_payload_detection` | Résultat de détection + `structure_hash` | FK `raw_notification_id`, `INDEX (tenant_id, format, structure_hash)` |
| `amis_parser_definition` | Parseurs Java et mappings déclaratifs versionnés | `UNIQUE (tenant_id, parser_id, version)` |
| `amis_alert_instance` | État courant et cycle actif | `UNIQUE (tenant_id, canonical_key)`, `INDEX (tenant_id, status, severity_normalized)` |
| `amis_alert_instance_history` | Journal append-only des transitions | `INDEX (alert_instance_id, transitioned_at DESC)` |
| `amis_alert_event` | Événements canoniques émis | PK `event_id`, `INDEX (tenant_id, occurred_at DESC)` |
| `amis_outbox_event` | File transactionnelle de publication | `INDEX (status, next_attempt_at)` (partiel `WHERE status = 'PENDING'`) |
| `amis_quarantine_item` | Payloads/alertes en quarantaine + motif | `INDEX (tenant_id, status, structure_hash, created_at DESC)` |
| `amis_replay_job` | Suivi asynchrone des jobs de replay | `INDEX (tenant_id, status, created_at DESC)` |
| `amis_processing_attempt` | Historique immuable des tentatives/replays | FK `raw_notification_id` |

*(Verrou distribué réutilisant `JdbcCycleLock` et audit chaîné réutilisant `V11__audit_chain` d'Argos Supervisor.)*

### 11.2 Politique de stockage brut (ADR-AMIS-02)

- `sha256_raw` est toujours calculé sur les octets bruts avant toute transformation.
- **`SCRUBBED_BEFORE_STORE` (défaut) :** le corps passe par `ToolOutputScrubber`, les chemins masqués sont consignés dans `scrubbed_fields`, et le corps nettoyé est conservé en `BYTEA` (préserve les octets exacts hors secrets) ou sur stockage objet S3 (`object_uri`, `size_bytes`, `sha256_stored`) au-delà d'un seuil (ex. `64 KiB`).
- **`ENCRYPTED_RAW` (opt-in forensique) :** octets bruts chiffrés par chiffrement enveloppe (AES-256-GCM + clé KMS / clé de données rotative), lecture restreinte au rôle `RAW_PAYLOAD_READER` avec motif obligatoire audité et rétention courte (défaut `7j`).

### 11.3 Politiques de rétention (indicatives, configurables par environnement)

| Donnée | Rétention par défaut | Purge |
|---|---|---|
| `amis_raw_notification` (`ENCRYPTED_RAW`) | `7 jours` | Purge planifiée sous verrou distribué + entrée d'audit |
| `amis_raw_notification` (`SCRUBBED_BEFORE_STORE`) | `30 jours` | Idem |
| `amis_quarantine_item` (non résolu / résolu) | `90 jours` / `30 jours` | Idem |
| `amis_alert_event` & `amis_alert_instance_history` | `180 jours` | Partitionnement mensuel PostgreSQL recommandé |
| `amis_outbox_event` (publié) | `7 jours` | Nettoyage périodique |
| Audit chaîné (`V11`) | `365 jours` minimum | Export/archivage vérifié avant purge |

---

## 12. Traitement asynchrone, Outbox et concurrence multi-réplicas

### 12.1 Abstraction transport

```java
public interface AlertEventPublisher {
    PublishResult publish(OutboxRecord record);
}
```

Deux implémentations interchangeables :
- **Mode PostgreSQL seul (défaut) :** livraison directe vers l'adaptateur `AlertIntake` d'Argos Supervisor (in-process ou HTTP interne authentifié avec clé d'idempotence `X-Idempotency-Key: <eventId>`).
- **Mode Kafka (opt-in) :** topics `argos.monitoring.raw`, `argos.monitoring.normalized`, `argos.monitoring.health`, `argos.monitoring.quarantine`, partitionnés par `tenant_id + ":" + canonical_key` pour garantir l'ordre des transitions d'une même instance d'alerte.

### 12.2 Concurrence multi-réplicas (garanties explicites)

- **Workers d'ingestion & Outbox :** prélèvement par lots via `SELECT ... FROM amis_outbox_event WHERE status = 'PENDING' AND next_attempt_at <= now() ORDER BY created_at LIMIT 50 FOR UPDATE SKIP LOCKED`, avec bail `leased_until` afin qu'un worker tué brutalement soit repris automatiquement après expiration du bail (ex. `60s`).
- **Collecte Pull Prometheus :** chaque source est protégée par un verrou distribué `JdbcCycleLock` (jamais de `@Scheduled` nu sans verrou, conformément aux invariants d'[`AGENTS.md`](../AGENTS.md)).
- **Garantie de livraison :** *at-least-once* de bout en bout, combinée à des consommateurs idempotents par `eventId` et `(tenant_id, canonical_key, cycle_id)`.

---

## 13. Quarantaine et replay asynchrone

### 13.1 Motifs normalisés de quarantaine

`UNKNOWN_FORMAT`, `PARTIAL_EXTRACTION`, `AMBIGUOUS_PARSER`, `SCHEMA_VALIDATION_FAILED`, `NORMALIZATION_ERROR`, `MISSING_REQUIRED_FIELD`, `RETRY_EXHAUSTED`.

### 13.2 Jobs de replay asynchrones et bornés

Un replay ne s'exécute jamais dans la requête HTTP :
- `POST /api/v1/monitoring/replay-jobs` crée un `amis_replay_job` borné (critères : `sourceId`, `structureHash`, `quarantineIds` ou fenêtre temporelle max `7j`, plafond de volume ex. `10 000` items, `parserId` + `parserVersion` explicites, mode `DRY_RUN` ou `APPLY`, et motif obligatoire).
- Le worker traite le job de façon idempotente, crée une nouvelle `amis_processing_attempt` sans écraser l'historique précédent, met à jour `processed / succeeded / failed`, et supporte l'annulation (`POST /api/v1/monitoring/replay-jobs/{jobId}/cancel`).

---

## 14. API REST AMIS (OpenAPI 3.1 & RFC 9457)

Toutes les routes ci-dessous sont multi-tenant (filtrées par `ActorIdentity`), paginées (`cursor` ou `page`/`size` borné à `100`), horodatées en ISO 8601 UTC et retournent leurs erreurs en **RFC 9457 (`application/problem+json`)** avec `correlationId` et `errorCode`.

### 14.1 Sources et requêtes Prometheus

| Méthode | Route | Rôle min. | Fonction |
|---|---|---|---|
| `GET` | `/api/v1/monitoring/sources` | `VIEWER` | Lister les sources du locataire |
| `POST` | `/api/v1/monitoring/sources` | `ADMIN` | Créer une source (validation SSRF incluse) |
| `GET` | `/api/v1/monitoring/sources/{id}` | `VIEWER` | Lire une source (sans secrets) |
| `PUT` | `/api/v1/monitoring/sources/{id}` | `ADMIN` | Modifier une source |
| `DELETE` | `/api/v1/monitoring/sources/{id}` | `ADMIN` | Désactiver ou supprimer selon politique |
| `POST` | `/api/v1/monitoring/sources/{id}/test` | `OPERATOR` | Tester connexion, TLS, auth et version |
| `GET` | `/api/v1/monitoring/sources/{id}/health` | `VIEWER` | Santé détaillée, latence, état *watchdog* |
| `POST` | `/api/v1/monitoring/sources/{id}/query` | `OPERATOR` | Exécuter une requête PromQL de diagnostic bornée |

### 14.2 Webhooks et réceptions

| Méthode | Route | Rôle min. | Fonction |
|---|---|---|---|
| `POST` | `/api/v1/ingestion/webhooks/{endpointId}` | `INGESTION` / secret endpoint | Recevoir un webhook (`202 Accepted`) |
| `GET` | `/api/v1/ingestion/notifications` | `VIEWER` | Rechercher les réceptions (métadonnées) |
| `GET` | `/api/v1/ingestion/notifications/{id}` | `VIEWER` | Consulter métadonnées et détection |
| `GET` | `/api/v1/ingestion/notifications/{id}/payload` | `RAW_PAYLOAD_READER` | Consulter le payload conservé (audité, motif requis si `ENCRYPTED_RAW`) |

### 14.3 Formats, parseurs et quarantaine / replay

| Méthode | Route | Rôle min. | Fonction |
|---|---|---|---|
| `GET` | `/api/v1/monitoring/parsers` | `VIEWER` | Lister les parseurs et leurs statuts (`DRAFT`/`SHADOW`/`ACTIVE`) |
| `POST` | `/api/v1/monitoring/parsers` | `PARSER_ADMIN` | Créer un mapping déclaratif en `DRAFT` |
| `GET` | `/api/v1/monitoring/parsers/{id}` | `VIEWER` | Consulter un parseur et ses versions |
| `POST` | `/api/v1/monitoring/parsers/test` | `OPERATOR` | Tester un parseur/mapping sur un exemple |
| `POST` | `/api/v1/monitoring/parsers/{id}/transition` | `PARSER_ADMIN` | Passer en `SHADOW`, `ACTIVE` ou `RETIRED` (audité) |
| `GET` | `/api/v1/monitoring/formats/unknown` | `VIEWER` | Lister les groupes de formats inconnus par `structure_hash` |
| `GET` | `/api/v1/monitoring/quarantine` | `VIEWER` | Lister les éléments en quarantaine (filtres motif, source, période) |
| `POST` | `/api/v1/monitoring/quarantine/{id}/dismiss` | `OPERATOR` | Clore un élément de quarantaine avec motif audité |
| `POST` | `/api/v1/monitoring/replay-jobs` | `OPERATOR` | Lancer un job asynchrone de replay (`DRY_RUN` ou `APPLY`) |
| `GET` | `/api/v1/monitoring/replay-jobs/{jobId}` | `VIEWER` | Suivre l'avancement d'un job de replay |
| `POST` | `/api/v1/monitoring/replay-jobs/{jobId}/cancel` | `OPERATOR` | Annuler un job de replay en cours |

### 14.4 Alertes, événements et santé AMIS

| Méthode | Route | Rôle min. | Fonction |
|---|---|---|---|
| `GET` | `/api/v1/monitoring/alerts` | `VIEWER` | Rechercher les `AlertInstance` (filtres + pagination) |
| `GET` | `/api/v1/monitoring/alerts/{id}` | `VIEWER` | Consulter une instance et son état de réconciliation |
| `GET` | `/api/v1/monitoring/alerts/{id}/history` | `VIEWER` | Historique des transitions |
| `GET` | `/api/v1/monitoring/events` | `VIEWER` | Rechercher les `AlertEvent` canoniques |
| `GET` | `/api/v1/monitoring/health` | `VIEWER` | Synthèse AMIS (sources, files, quarantaine, lag outbox) |

---

## 15. Sécurité et gouvernance

- **Webhooks entrants :** TLS 1.2+ obligatoire, secret par endpoint avec **double clé de rotation** (aucune coupure lors du renouvellement), mTLS ou OIDC, rate-limit, anti *zip bomb*, profondeur JSON bornée, en-têtes sensibles (`Authorization`, `Cookie`, `X-Api-Key`) jamais journalisés.
- **Prometheus sortant :** TLS vérifié, `Redirect.NEVER`, validation IP anti-SSRF / DNS rebinding, secrets externalisés, garde-fous PromQL.
- **Données externes & IA :** tout texte externe transmis à Argos Supervisor ou à un agent IA est encapsulé comme donnée non fiable (`<tool_result trust="untrusted">`), échappé dans Argos Portal (CSP stricte sans script inline), et ne peut **jamais** autoriser d'action opérationnelle.
- **RBAC (aligné moindre privilège) :**
  - `MONITORING_VIEWER` : consultation des métadonnées, alertes, santé (sans brut chiffré).
  - `MONITORING_OPERATOR` : tests de connexion, requêtes PromQL de diagnostic, test de parseur, jobs de replay et clôture de quarantaine.
  - `MONITORING_ADMIN` : CRUD des sources et endpoints.
  - `PARSER_ADMIN` : création et promotion `SHADOW`/`ACTIVE`/`RETIRED` des mappings déclaratifs.
  - `RAW_PAYLOAD_READER` : lecture auditée des payloads bruts.
  - `AUDITOR` : lecture de la chaîne d'audit et vérification d'intégrité.
  - `INGESTION` : rôle technique minimal limité à `POST /api/v1/ingestion/webhooks/{endpointId}` (équivalent au rôle `ALERTS` d'Argos Supervisor).

---

## 16. Observabilité et objectifs de service (SLO indicatifs)

### 16.1 Métriques Micrometer / Prometheus (faible cardinalité stricte)

Labels autorisés uniquement : `source_key`, `source_type`, `environment`, `format`, `parser_id`, `outcome`, `reason`, `http_status`. **Interdiction absolue** de `fingerprint`, `notificationId`, `alertname` libre ou URL en label. Voir aussi [`OBSERVABILITE.md`](OBSERVABILITE.md).

```text
argos_amis_webhook_requests_total{source_key,http_status}
argos_amis_webhook_rejected_total{source_key,reason}
argos_amis_webhook_truncated_alerts_total{source_key}
argos_amis_payload_persist_duration_seconds{source_key}
argos_amis_payloads_pending{source_type}
argos_amis_payloads_quarantined{source_key,reason}
argos_amis_parser_executions_total{parser_id,mode,outcome}   # mode: active | shadow
argos_amis_processing_duration_seconds{parser_id}
argos_amis_reconciliation_mismatches_total{source_key,kind}
argos_amis_replay_items_total{mode,outcome}
argos_amis_prometheus_requests_total{source_key,endpoint,outcome}
argos_amis_prometheus_request_duration_seconds{source_key,endpoint}
argos_amis_source_up{source_key,source_type}                 # 1=UP, 0.5=DEGRADED, 0=DOWN
argos_amis_outbox_pending
argos_amis_outbox_oldest_age_seconds
argos_amis_event_publish_failures_total{transport}
```

### 16.2 SLO indicatifs et seuils d'alerte de départ

| Indicateur | Objectif cible indicatif | Alerte suggérée |
|---|---|---|
| Latence ingestion synchrone (`POST webhook` → `202`) | `p95 < 100 ms`, `p99 < 300 ms` | `p95 > 500 ms` sur 5 min |
| Âge du plus vieil événement `amis_outbox_event` en attente | `< 10 s` | `> 60 s` (warning), `> 300 s` (critical) |
| Taux de `5xx` sur webhooks entrants | `0 %` | `> 0` sur 2 min |
| Expiration *Watchdog* Alertmanager | `0` | Immédiat après `2 × repeat_interval + 2 min` |
| Croissance quarantaine `UNKNOWN_FORMAT` | `0` sur sources stables | Hausse brutale (> 10 / 15 min) |

### 16.3 Logs et traces OpenTelemetry

Logs JSON structurés avec `traceId`, `spanId`, `correlationId`, `tenantId`, `sourceKey`, `notificationId`, `parserId`, `parserVersion`, `errorCode`. **Jamais** le payload complet par défaut. Propagation W3C Trace Context (`traceparent`) vers l'outbox et vers Argos Supervisor.

---

## 17. Résilience, disponibilité et modes dégradés

- **Kubernetes :** `>= 2` réplicas API, workers réplicables (`SKIP LOCKED`), sondes `/actuator/health/liveness` (processus vivant uniquement) et `/actuator/health/readiness` (PostgreSQL + stockage requis joignables), `graceful shutdown` avec drainage des requêtes et libération propre des baux workers.
- **Matrice des pannes :**

| Défaillance | Comportement garanti |
|---|---|
| Prometheus indisponible | `source_up = 0`, disjoncteur ouvert, **aucune** résolution implicite d'alerte |
| Alertmanager ne joint plus AMIS | Réessai émetteur ; détection côté AMIS par expiration *Watchdog* |
| PostgreSQL indisponible | Webhook renvoie `503`, readiness passe `DOWN`, aucun `2xx` trompeur |
| Kafka / Supervisor indisponible | `amis_outbox_event` retient les événements ; `argos_amis_outbox_oldest_age_seconds` alerte |
| Parseur en erreur / ambigu | Quarantaine unitaire (n'impacte pas les autres alertes du lot) |
| Worker tué brutalement | Reprise automatique après expiration du bail `leased_until` |
| Stockage objet S3 indisponible (si requis) | Webhook renvoie `503` tant que la conservation requise n'est pas assurée |

---

## 18. Interface dans Argos Portal

1. **Sources de supervision :** liste multi-tenant, type, environnement, état `UP/DEGRADED/DOWN/UNKNOWN`, dernier *watchdog*, lien Prometheus ↔ Alertmanager.
2. **Détail source :** configuration non sensible, rotation de secret (état clé primaire / secondaire), test de connexion et historique de santé.
3. **Réceptions webhook :** date, source, taille, `truncatedBySender`, format détecté, statut.
4. **Formats inconnus :** regroupement par `structure_hash`, volume, extrait structurel expurgé (clés/types uniquement), bouton « Proposer mapping (brouillon) ».
5. **Parseurs & Shadow :** cycle `DRAFT -> TESTED -> SHADOW -> ACTIVE`, comparaison des résultats Shadow, banc de test interactif et bouton rollback.
6. **Quarantaine & Jobs de replay :** filtrage par motif, création de job `DRY_RUN` / `APPLY`, barre de progression et annulation.
7. **Alertes actives & Réconciliation :** statut canonique, indicateur Push/Pull, sévérité, lien direct vers l'investigation Argos Supervisor associée.
8. **Santé AMIS :** lag outbox, files, taux de rejet, disponibilité des sources.

---

## 19. Découverte assistée par IA des formats inconnus (gouvernée)

Fonction opt-in (hors socle V1), alignée sur la gouvernance SIM d'Argos Supervisor (voir [`GUIDE-COMPLET-AGENT.md`](GUIDE-COMPLET-AGENT.md)) :

1. Regrouper les payloads `UNKNOWN_JSON` par `structure_hash`.
2. Produire un **échantillon structurel anonymisé et expurgé** (valeurs sensibles masquées, pas de secrets, encapsulé `<tool_result trust="untrusted">`).
3. Demander au modèle de proposer un **mapping déclaratif** (JSON Pointer + transformations liste blanche, jamais de code exécutable) accompagné de cas de tests attendus (contrats déterministes type `ProbeContract`).
4. Enregistrer la proposition en statut **`DRAFT`** avec provenance `(provider, model, structure_hash)`.
5. Faire exécuter automatiquement les tests de non-régression déterministes sur les exemples historiques (`DRAFT -> TESTED`).
6. Activer en mode **`SHADOW`** sur le trafic réel après revue `PARSER_ADMIN`, puis promouvoir en **`ACTIVE`** uniquement sur validation humaine explicite (et réversible par rollback).

---

## 20. Stratégie de tests et critères d'acceptation

### 20.1 Tests unitaires et propriétés

- Alertmanager v4 standard, multi-alertes, `truncatedAlerts > 0`, **`endsAt: "0001-01-01T00:00:00Z"` → `null`**, horloge décalée.
- Déduplication avec `ignored_labels`, garde **hors séquence** (`resolved` puis `firing` retardé ne rouvre pas l'instance), nouveau cycle légitime (`startsAt > last_ends_at`).
- Réconciliation Push/Pull (tous les cas de la matrice §5.5, y compris `pending` Prometheus et `NaN`/`+Inf`/`-Inf`).
- Détection d'ambiguïté entre parseurs, sévérité inconnue → `UNKNOWN`, DSL déclaratif (rejet de toute expression hors liste blanche et test anti-ReDoS).

### 20.2 Tests d'intégration (Testcontainers PostgreSQL + WireMock / Stub Prometheus)

- Authentification endpoint (clé primaire, clé secondaire en rotation, token invalide `401`, source désactivée `403`, `Content-Type` invalide `415`).
- Persistance atomique avant `202`, panne PostgreSQL → `503`.
- Concurrence multi-workers (`SKIP LOCKED`) et reprise après expiration de bail.
- Outbox transactionnelle (PostgreSQL seul et adaptateur Kafka) + idempotence consommateur.
- Verrou distribué de collecte multi-Prometheus (2 réplicas ne scrapent pas en double).
- Job de replay asynchrone (`DRY_RUN` puis `APPLY`), annulation, et traçabilité `amis_processing_attempt`.

### 20.3 Tests de sécurité

- Payload surdimensionné (`413`), *zip bomb* gzip (`413`), imbrication JSON > 32 (`400`), `maxAlertsPerPayload` dépassé (`413`).
- Masquage `url_query_secret` et secrets dans labels/annotations **avant** persistance et dans les logs.
- SSRF : URL privée/link-local, redirection HTTP 302 (`Redirect.NEVER`), DNS rebinding.
- Isolation inter-tenant stricte (un `ADMIN` du tenant A ne voit jamais une source, quarantaine ou alerte du tenant B).
- Élévation de privilège interdite (lecture brut sans `RAW_PAYLOAD_READER`, promotion parseur sans `PARSER_ADMIN`).

### 20.4 Critères d'acceptation V1 (mesurables)

1. Deux tenants distincts administrent chacun plusieurs sources Prometheus et Alertmanager en isolation complète.
2. Un webhook Alertmanager v4 valide est persisté avant réponse `202` ; une panne base renvoie `503`.
3. Un lot mixte (alertes valides + 1 alerte sans `alertname`) produit les événements valides et isole l'alerte défectueuse en quarantaine sans bloquer le lot.
4. `endsAt: "0001-01-01T00:00:00Z"` est normalisé à `null` ; un événement `firing` retardé n'annule pas une résolution plus récente.
5. Un JSON inconnu est conservé, regroupé par `structure_hash` et consultable sans perte silencieuse.
6. Aucun secret d'URL (`url_query_secret`) ni en-tête d'authentification n'apparaît dans les tables, réponses ou logs.
7. Une panne Prometheus ou une absence de série ne clôture aucune alerte active.
8. La disparition du signal `Watchdog` passe la source Alertmanager en `DEGRADED`/`DOWN`.
9. Un job de replay asynchrone retraite la quarantaine de manière idempotente et auditée après mise à jour d'un parseur.
10. Les `AlertEvent` sont consommés par Argos Supervisor (`AlertIntake`) sans doublon d'investigation.

---

## 21. Découpage de réalisation (aligné migration ARGOS)

| Lot | Périmètre | Livrable vérifiable |
|---|---|---|
| **Lot 1 — Socle, multi-tenant & réception** | Module dans `Kex-anHarness` (Spring Boot 4.2), Flyway `V23+`, `Source Registry`, double clé de rotation, webhook `202` + `ToolOutputScrubber`, `amis_raw_notification`, métriques & audit chaîné | Ingestion durable sécurisée + tests Testcontainers & sécurité |
| **Lot 2 — Parsing, canonique & cycle de vie** | Détecteur, `alertmanager-v4`, générique prudent, `endsAt` zéro Go, déduplication `ignored_labels`, anti-désordre, `AlertInstance`, quarantaine unitaire | Zéro perte, tests unitaires + propriétés complets |
| **Lot 3 — Prometheus Pull & réconciliation** | Connecteur multi-instance anti-SSRF, verrou distribué, garde-fous PromQL, matrice Push/Pull, *Watchdog*, façade ENF compatible `RequirementQuery` | Collecte multi-Prometheus fiable + réconciliation vérifiée |
| **Lot 4 — Industrialisation & Replay** | Outbox `SKIP LOCKED` + baux workers, adaptateur Kafka opt-in, jobs de replay asynchrones, DSL déclaratif + mode `SHADOW`, durcissement K8s | Haute disponibilité multi-réplicas & replay audité |
| **Lot 5 — Intégration Supervisor, Portal & IA** | Adaptateur `AlertIntake` / bascule `RequirementService`, écrans Argos Portal, assistance IA `DRAFT -> TESTED -> SHADOW -> ACTIVE` | Chaîne bout en bout ARGOS opérationnelle |

---

## 22. Synthèse des évolutions v1.0 → v2.0

| Axe | État en v1.0 | Correction / Complément en v2.0 |
|---|---|---|
| Socle & alignement ARGOS | Spring Boot 3, ignore `Kex-anHarness` | **Spring Boot 4.2**, module intégré dans `Kex-anHarness` (ADR-AMIS-01), partage clair AMIS vs Argos Supervisor (ADR-08) |
| Multi-tenant | Mentionné en §4.1 mais absent des schémas/API | `tenant_id` obligatoire partout (`MonitoringSource`, `AlertEvent`, clés d'unicité, RBAC, isolation inter-tenant) |
| Réalité Alertmanager / Prometheus | Omet `truncatedAlerts`, `endsAt` zéro Go, `pending`, `NaN`/`±Inf`, absence de `fingerprint` Pull, limite HMAC | Tous pris en charge explicitement + matrice Push/Pull + `canonical_key` + *Watchdog* |
| Conservation brut vs secrets | Tension non résolue entre brut byte-for-byte et absence de secrets | Politique explicite `SCRUBBED_BEFORE_STORE` par défaut / `ENCRYPTED_RAW` opt-in forensique (ADR-AMIS-02) |
| Concurrence & Outbox | Table `outbox_event` oubliée, concurrence workers/scrape non décrite | Schéma complet (`amis_outbox_event`, `JdbcCycleLock`, `amis_quarantine_item`, `amis_replay_job`), `SKIP LOCKED` + baux |
| Désordre & cycle de vie | `UNKNOWN` absent du diagramme ; résurrection possible sur événement retardé | Machine à états complète + garde anti-désordre (`startsAt > last_ends_at`) + `ignored_labels` |
| Sécurité & API | Pas de `415`, pas d'anti *zip bomb*, pas de double clé rotation, pas d'API quarantaine/replay async/query | RFC 9457, `{endpointId}` globalement unique (ADR-AMIS-03), double clé sans coupure, `Redirect.NEVER` + anti DNS rebinding, garde-fous PromQL |
| DSL personnalisé & IA | « Déclaratif » sans contrat ni validation sur trafic réel | JSON Pointer + liste blanche anti-ReDoS + cycle `DRAFT -> TESTED -> SHADOW -> ACTIVE` |

---

**Fin du document — ARGOS Supervision (AMIS), spécification technique v2.0.**
