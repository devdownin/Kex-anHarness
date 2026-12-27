-- Politiques PostgreSQL Row-Level Security (RLS) pour AMIS (§11.4, docs/ARGOS-SUPERVISION-AMIS.md).
-- À appliquer uniquement sur PostgreSQL 16+ (non applicable sur H2).
-- En début de transaction applicative : SET LOCAL app.tenant_id = '<tenant>';

DO $$
DECLARE
  tbl TEXT;
BEGIN
  FOREACH tbl IN ARRAY ARRAY[
    'amis_monitoring_source',
    'amis_source_health',
    'amis_raw_notification',
    'amis_ingestion_rejection',
    'amis_payload_detection',
    'amis_alert_instance',
    'amis_alert_instance_history',
    'amis_alert_event',
    'amis_quarantine_item',
    'amis_audit_entry',
    'amis_declarative_parser',
    'amis_parser_shadow_result',
    'amis_outbox_event',
    'amis_replay_job'
  ]
  LOOP
    EXECUTE format('ALTER TABLE %I ENABLE ROW LEVEL SECURITY', tbl);
    EXECUTE format('ALTER TABLE %I FORCE ROW LEVEL SECURITY', tbl);
    EXECUTE format('DROP POLICY IF EXISTS amis_tenant_isolation ON %I', tbl);
    EXECUTE format(
      'CREATE POLICY amis_tenant_isolation ON %I USING (tenant_id = current_setting(''app.tenant_id'', true)) WITH CHECK (tenant_id = current_setting(''app.tenant_id'', true))',
      tbl
    );
  END LOOP;
END $$;
