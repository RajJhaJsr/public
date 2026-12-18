-- Run as schema owner AFTER migration, in each application database.
-- Create nfr_app externally with a managed secret; migration owner stays separate.
GRANT USAGE ON SCHEMA public TO nfr_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO nfr_app;
REVOKE UPDATE, DELETE, TRUNCATE ON audit_events FROM nfr_app;
GRANT SELECT, INSERT ON audit_events TO nfr_app;
REVOKE CREATE ON SCHEMA public FROM nfr_app;
-- The mutable audit head supports sequencing. Export trusted heads to an independent
-- immutable archive; a database administrator can still rewrite this database.
