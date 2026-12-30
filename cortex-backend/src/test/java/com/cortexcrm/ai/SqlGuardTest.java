package com.cortexcrm.ai;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Security-critical: SqlGuard must allow only single read-only SELECTs on whitelisted tables. */
class SqlGuardTest {

    private final SqlGuard guard = new SqlGuard();

    @Test
    void allowsPlainSelectOnAllowedTable() {
        String sql = "SELECT id, name FROM contacts WHERE status = 'NEW'";
        assertEquals(sql, guard.validate(sql));
    }

    @Test
    void allowsJoinAcrossAllowedTables() {
        String sql = "SELECT d.title FROM deals d JOIN contacts c ON c.id = d.contact_id";
        assertEquals(sql, guard.validate(sql));
    }

    @Test
    void stripsCodeFences() {
        String fenced = "```sql\nSELECT id FROM users\n```";
        assertEquals("SELECT id FROM users", guard.validate(fenced));
    }

    @Test
    void rejectsInsertUpdateDeleteDrop() {
        for (String sql : new String[]{
                "INSERT INTO users(name) VALUES('x')",
                "UPDATE deals SET value = 0",
                "DELETE FROM contacts",
                "DROP TABLE users"}) {
            assertThrows(ResponseStatusException.class, () -> guard.validate(sql), sql);
        }
    }

    @Test
    void rejectsMultipleStatements() {
        assertThrows(ResponseStatusException.class,
                () -> guard.validate("SELECT 1 FROM users; DROP TABLE users"));
    }

    @Test
    void rejectsDisallowedTable() {
        assertThrows(ResponseStatusException.class,
                () -> guard.validate("SELECT * FROM audit_logs"));
    }

    @Test
    void rejectsSchemaQualifiedTable() {
        assertThrows(ResponseStatusException.class,
                () -> guard.validate("SELECT * FROM information_schema.tables"));
    }

    @Test
    void rejectsForbiddenKeywordEvenWithSelectPrefix() {
        assertThrows(ResponseStatusException.class,
                () -> guard.validate("SELECT * FROM contacts WHERE id IN (SELECT id FROM contacts); TRUNCATE contacts"));
    }

    @Test
    void allowsDeleteLiteralInsideStringWithoutTripping() {
        // 'DELETE' as a filter value must not trigger the forbidden-keyword scan.
        String sql = "SELECT id FROM activities WHERE notes = 'please DELETE later'";
        assertEquals(sql, guard.validate(sql));
    }

    @Test
    void rejectsEmpty() {
        assertThrows(ResponseStatusException.class, () -> guard.validate("  "));
    }

    @Test
    void rejectsSecretsCatalogsAndSqlStringFunctions() {
        for (String sql : new String[]{
                "SELECT email, password_hash FROM users",
                "SELECT pg_sleep(60)",
                "SELECT pg_read_file('/etc/passwd')",
                "SELECT current_setting('server_version')",
                "SELECT query_to_xml('select * from audit_logs', true, true, '')",
                "SELECT table_name FROM information_schema.tables"}) {
            assertThrows(ResponseStatusException.class, () -> guard.validate(sql), sql);
        }
    }

    @Test
    void allowsExtractFromColumn() {
        String sql = "SELECT EXTRACT(YEAR FROM close_date) AS y, SUM(value) FROM deals GROUP BY 1";
        assertEquals(sql, guard.validate(sql));
    }

    @Test
    void scopeShadowsTablesAndHidesPasswordHash() {
        String wrapped = guard.scope("SELECT * FROM users", 7L, true);
        assertTrue(wrapped.startsWith("WITH users AS (SELECT id, name, email, role, created_at, updated_at FROM public.users WHERE id = 7)"));
        assertTrue(wrapped.contains("contacts AS (SELECT * FROM public.contacts WHERE assigned_to = 7)"));
        assertTrue(wrapped.contains("activities AS (SELECT * FROM public.activities WHERE created_by = 7)"));
        assertTrue(wrapped.endsWith("SELECT * FROM users\n) AS ai_q"));
        assertFalse(guard.scope("SELECT 1", 7L, false).contains("WHERE"));
    }
}
