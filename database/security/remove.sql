-- Removes everything that security/setup.sql created: the schema shop and its roles.
SET client_min_messages = warning;
DROP SCHEMA IF EXISTS shop CASCADE;
DO $$
DECLARE
    r text;
BEGIN
    FOR r IN
        SELECT rolname FROM pg_roles
        WHERE rolname IN ('shop_app', 'shop_report', 'shop_write', 'shop_read', 'shop_owner')
    LOOP
        EXECUTE format('DROP OWNED BY %I CASCADE', r);
        EXECUTE format('DROP ROLE %I', r);
    END LOOP;
END $$;
RESET client_min_messages;
