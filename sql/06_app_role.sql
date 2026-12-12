-- Least-privilege login for the Java layer. Run once as a superuser, after 01_schema.sql:
--   psql -U postgres -d akoma_fitness -f sql/06_app_role.sql
-- psql asks for the new role's password at the \password line, so it is never stored in a file.
-- The application can read and write the business tables but cannot change the schema, and it can
-- only add to the audit log, never edit or erase it (a trigger enforces the same rule).

CREATE ROLE akoma_app LOGIN;
\password akoma_app

GRANT CONNECT ON DATABASE akoma_fitness TO akoma_app;
GRANT USAGE ON SCHEMA public TO akoma_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO akoma_app;
REVOKE UPDATE, DELETE ON audit_log FROM akoma_app;