-- PostgreSQL 17, pgvector >=0.8.0, pg_search 0.26.3. Migration owner differs from retrieval/ingestion roles.
CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS pg_search;
ALTER TABLE chunk ADD COLUMN embedding vector(1024);
CREATE INDEX chunk_dense_idx ON chunk USING hnsw (embedding vector_cosine_ops) WHERE kind='CHILD';
CREATE INDEX chunk_bm25_idx ON chunk USING paradedb (id,search_text,tenant,version_id,kind);
ALTER TABLE document ENABLE ROW LEVEL SECURITY;
ALTER TABLE document FORCE ROW LEVEL SECURITY;
CREATE POLICY document_read ON document FOR SELECT USING(tenant=current_setting('app.tenant',true) AND EXISTS(SELECT 1 FROM document_acl a WHERE a.document_id=document.id AND a.tenant=document.tenant AND a.principal=current_setting('app.principal',true)));
ALTER TABLE document_version ENABLE ROW LEVEL SECURITY;
ALTER TABLE document_version FORCE ROW LEVEL SECURITY;
CREATE POLICY version_read ON document_version FOR SELECT USING(tenant=current_setting('app.tenant',true) AND EXISTS(SELECT 1 FROM document_acl a WHERE a.document_id=document_version.document_id AND a.tenant=document_version.tenant AND a.principal=current_setting('app.principal',true)));
ALTER TABLE chunk ENABLE ROW LEVEL SECURITY;
ALTER TABLE chunk FORCE ROW LEVEL SECURITY;
CREATE POLICY chunk_read ON chunk FOR SELECT USING(tenant=current_setting('app.tenant',true) AND EXISTS(SELECT 1 FROM document_acl a WHERE a.document_id=chunk.document_id AND a.tenant=chunk.tenant AND a.principal=current_setting('app.principal',true)));
ALTER TABLE entity_reference ENABLE ROW LEVEL SECURITY;
ALTER TABLE entity_reference FORCE ROW LEVEL SECURITY;
CREATE POLICY entity_read ON entity_reference FOR SELECT USING(tenant=current_setting('app.tenant',true) AND EXISTS(SELECT 1 FROM chunk c WHERE c.id=entity_reference.chunk_id));
CREATE POLICY document_write ON document FOR ALL TO copilot_ingest USING(tenant=current_setting('app.tenant',true)) WITH CHECK(tenant=current_setting('app.tenant',true));
CREATE POLICY version_write ON document_version FOR ALL TO copilot_ingest USING(tenant=current_setting('app.tenant',true)) WITH CHECK(tenant=current_setting('app.tenant',true));
CREATE POLICY chunk_write ON chunk FOR ALL TO copilot_ingest USING(tenant=current_setting('app.tenant',true)) WITH CHECK(tenant=current_setting('app.tenant',true));
CREATE POLICY entity_write ON entity_reference FOR ALL TO copilot_ingest USING(tenant=current_setting('app.tenant',true)) WITH CHECK(tenant=current_setting('app.tenant',true));
-- Explicit grants; the runtime never owns these tables or bypasses RLS.
GRANT SELECT ON document,document_version,chunk,entity_reference TO copilot_app;
GRANT SELECT,INSERT,UPDATE,DELETE ON document,document_version,chunk,entity_reference TO copilot_ingest;
GRANT SELECT,INSERT,UPDATE,DELETE ON tenant_policy,principal_record,document_acl,ingestion_job,workflow_run,run_artifact,budget_ledger,model_attempt,trajectory_event,review_task,review_decision,release_record,outbox,feedback,experiment_run TO copilot_app,copilot_ingest;
GRANT USAGE,SELECT ON ALL SEQUENCES IN SCHEMA public TO copilot_app,copilot_ingest;
