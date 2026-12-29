// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 Kex Agent AI Contributors

// Ce qu'un outil a fait, dit à un superviseur. Le nom technique reste dans « Détails techniques » : c'est
// lui qu'on cherche dans l'audit. Un outil inconnu garde son nom, faute de quoi la réponse paraîtrait
// n'avoir rien consulté. Fonctions pures, testées sous Node (src/test/frontend/vocabulary.mjs), qui
// vérifie aussi que chaque outil d'argos-keywords.properties a sa phrase.
const PHRASES = {
  // Argos Explorer
  kex_list_topics: 'Liste des topics', kex_describe_topic: 'Description du topic',
  kex_preview_messages: 'Aperçu des messages', kex_infer_schema: 'Structure des messages',
  kex_schema_drift: 'Évolution de la structure des messages', kex_list_tables: 'Liste des tables',
  kex_sql_query: 'Requête SQL sur les messages', kex_build_join: 'Jointure entre topics',
  kex_deduce_data_model: 'Modèle de données', kex_run_audit: 'Audit du cluster',
  kex_get_audit: 'Résultat de l’audit du cluster', kex_suggest_kpis: 'Indicateurs proposés',
  kex_trace_key: 'Parcours d’une clé', kex_resume_trace: 'Suite du parcours d’une clé',
  kex_compare_traces: 'Comparaison de deux parcours', kex_consumer_lag: 'Retard des consommateurs',
  kex_consumer_lag_trend: 'Tendance du retard', kex_diagnose_consumer: 'Diagnostic d’un consommateur',
  kex_consumer_progress: 'Avancement d’un consommateur', kex_catch_up_estimate: 'Estimation du rattrapage',
  kex_pending_business_keys: 'Objets métier en attente', kex_topic_activity: 'Activité du topic',
  kex_flow_health: 'Santé du flux', kex_process_health: 'Santé des processus',
  kex_compare_process_state: 'Processus avant et après', kex_compare_windows: 'Comparaison de deux périodes',
  kex_incident_evidence: 'Dossier d’incident', kex_dlq_diagnosis: 'Diagnostic des rejets',
  kex_dlq_review: 'Revue des rejets', kex_topic_configuration: 'Configuration du topic',
  kex_topic_policy_review: 'Conformité de la configuration', kex_cluster_health: 'Santé du cluster',
  kex_recent_changes: 'Changements récents', kex_deployment_events: 'Déploiements récents',
  kex_list_forecastable_metrics: 'Métriques prévisibles', kex_forecast_metric: 'Prévision d’une métrique',
  kex_metric_history: 'Historique d’une métrique', kex_get_forecast_quality: 'Qualité des prévisions',
  kex_list_predicted_threshold_breaches: 'Seuils bientôt franchis',
  // Argos Architect
  repository_inventory: 'Inventaire du dépôt', dependency_graph: 'Dépendances du code',
  architecture_map: 'Carte de l’architecture', scan_heuristics: 'Recherche d’indices dans le code',
  analyze_ast: 'Complexité du code', analyze_debt_hotspots: 'Points de dette technique',
  analyze_context_signals: 'Décisions et contexte du projet', analyze_vap_dat: 'Analyse des dossiers d’architecture',
  discover_topology: 'Organisation des dépôts', extract_spec_surfaces: 'Interfaces exposées',
  kafka_flow_graph: 'Flux Kafka déclarés dans le code', kafka_landscape: 'Flux Kafka entre applications',
  data_model_graph: 'Modèle de données du code', commit_impact: 'Impact d’une modification',
  propose_nfr_candidates: 'Exigences proposées', extract_nfr_specs: 'Exigences déclarées',
  export_supervision_manifest: 'Manifeste de supervision', read_source_slice: 'Lecture du code',
  search_code: 'Recherche dans le code', get_reading_plan: 'Plan de lecture du code',
  get_story_brief: 'Présentation de l’application', system_landscape: 'Paysage applicatif',
  list_application_repositories: 'Dépôts de l’application', bootstrap_audit: 'Préparation de l’audit d’architecture',
  run_pre_audit: 'Pré-audit d’architecture', load_requirements: 'Lecture des exigences',
  get_audit_evidence: 'Preuves de l’audit', get_audit_plan: 'Plan de l’audit', compare_audits: 'Comparaison d’audits',
  generate_audit_report: 'Rapport d’audit', generate_daa: 'Dossier d’architecture applicative',
  generate_dex: 'Dossier d’exploitation', generate_dat: 'Dossier d’architecture technique',
  compare_dat: 'Comparaison de dossiers d’architecture', generate_application_dossier: 'Dossier de l’application',
  build_project_dossier: 'Dossier du projet', bootstrap_spec_workspace: 'Préparation des spécifications',
  validate_and_render_specs: 'Spécifications fonctionnelles', generate_spec_report: 'Document de spécifications',
  export_spec_artifacts: 'Contrats d’interface', get_business_rules: 'Règles métier',
  get_documentation_impact: 'Documentation à mettre à jour', get_audit_summary: 'Synthèse de l’audit',
  get_audit_history: 'Historique des audits', get_review_queue: 'Points à relire',
  export_remediation_issues: 'Actions de remédiation', get_component_context: 'Contexte d’un composant',
  // Argos RAG
  spectra_search: 'Recherche documentaire', spectra_list_documents: 'Liste des documents',
  spectra_preview_document: 'Lecture d’un document', spectra_ask: 'Question à la base documentaire',
  // Outils de l'agent lui-même
  supervision_state: 'État de la supervision', pending_decisions: 'Décisions en attente',
  kafka_topology_crosscheck: 'Flux déclarés et observés', recall_facts: 'Rappel de la mémoire',
  remember_fact: 'Ajout à la mémoire', read_skill: 'Lecture d’une compétence',
  read_delivered_context: 'Relecture du contexte', read_tool_result: 'Relecture d’un résultat',
  discover_tools: 'Recherche d’un outil', delegate_diagnostic: 'Diagnostic délégué',
  memory_search_similar_incidents: 'Incidents similaires', memory_get_validated_runbook: 'Procédure validée',
  memory_get_topology: 'Topologie du service',
};

/** Le nom annoncé par le serveur : la connexion est mise devant quand deux serveurs portent le même outil. */
export function toolPhrase(tool) {
  const name = String(tool ?? '');
  const bare = name.split('__').at(-1);
  return Object.hasOwn(PHRASES, bare) ? PHRASES[bare] : name;
}

/** Une ligne par outil et par issue, dans l'ordre des premiers appels : quatre fois le même se lit « × 4 ». */
export function groupedCalls(calls) {
  const groups = new Map();
  for (const call of calls ?? []) {
    const failed = Boolean(call.failed);
    const key = `${toolPhrase(call.tool)}|${failed}`;
    const group = groups.get(key) ?? { label: toolPhrase(call.tool), failed, count: 0 };
    group.count += 1;
    groups.set(key, group);
  }
  return [...groups.values()];
}
