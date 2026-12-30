package com.cortexcrm.ai;

import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

/**
 * Defensive whitelist check on AI-generated SQL.
 * Only single SELECT statements against known CRM tables are allowed.
 */
@Component
public class SqlGuard {

    private static final Set<String> FORBIDDEN = Set.of(
            "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "CREATE", "GRANT",
            "REVOKE", "TRUNCATE", "EXEC", "EXECUTE", "CALL", "MERGE", "COPY",
            "VACUUM", "ANALYZE", "REINDEX", "SET", "RESET", "BEGIN", "COMMIT",
            "ROLLBACK", "SAVEPOINT"
    );

    private static final Set<String> ALLOWED_TABLES = Set.of(
            "users", "contacts", "deals", "activities"
    );

    // Matches the table name (or alias expression) immediately after FROM or JOIN.
    // Captures schema.table or plain table — schema-qualified refs are rejected below.
    private static final Pattern TABLE_REF = Pattern.compile(
            "(?:FROM|JOIN)\\s+([\\w.]+)",
            Pattern.CASE_INSENSITIVE
    );

    // EXTRACT(YEAR FROM col) is not a table reference.
    private static final Pattern EXTRACT_FROM = Pattern.compile(
            "EXTRACT\\s*\\(\\s*\\w+\\s+FROM", Pattern.CASE_INSENSITIVE);

    // Secrets, system catalogs, and functions that can run SQL strings or read server state.
    private static final Pattern FORBIDDEN_IDENT = Pattern.compile(
            "\\b(password_hash|pg_\\w+|information_schema|current_setting|set_config"
                    + "|dblink\\w*|lo_\\w+|\\w*_to_xml\\w*|xmlparse|xpath\\w*)\\b",
            Pattern.CASE_INSENSITIVE);

    public String validate(String sql) {
        if (sql == null || sql.isBlank()) {
            throw new ResponseStatusException(BAD_REQUEST, "Empty SQL");
        }

        String cleaned = sql.trim();
        // strip code fences if Claude wrapped output
        if (cleaned.startsWith("```")) {
            int firstNewline = cleaned.indexOf('\n');
            if (firstNewline > 0) cleaned = cleaned.substring(firstNewline + 1);
            if (cleaned.endsWith("```")) cleaned = cleaned.substring(0, cleaned.length() - 3);
            cleaned = cleaned.trim();
        }

        // single statement only
        if (cleaned.contains(";")) {
            throw new ResponseStatusException(BAD_REQUEST, "Multiple statements not allowed");
        }

        String upper = cleaned.toUpperCase();
        if (!upper.startsWith("SELECT") && !upper.startsWith("WITH")) {
            throw new ResponseStatusException(BAD_REQUEST, "Only SELECT queries allowed");
        }

        // Strip string literals before keyword check so 'DELETE' in audit action filters
        // doesn't trigger a false positive on the DELETE forbidden keyword.
        String strippedUpper = upper.replaceAll("'[^']*'", "''");
        for (String word : FORBIDDEN) {
            if (strippedUpper.matches(".*\\b" + word + "\\b.*")) {
                throw new ResponseStatusException(BAD_REQUEST, "Forbidden keyword: " + word);
            }
        }

        Matcher bad = FORBIDDEN_IDENT.matcher(strippedUpper);
        if (bad.find()) {
            throw new ResponseStatusException(BAD_REQUEST, "Forbidden identifier: " + bad.group(1).toLowerCase());
        }

        // Whitelist every table referenced after FROM / JOIN — catches CTEs, subqueries,
        // and schema-qualified references like information_schema.tables or pg_catalog.pg_user.
        Matcher m = TABLE_REF.matcher(EXTRACT_FROM.matcher(cleaned).replaceAll("EXTRACT("));
        while (m.find()) {
            String ref = m.group(1).toLowerCase();
            if (ref.contains(".")) {
                throw new ResponseStatusException(BAD_REQUEST,
                        "Schema-qualified table references are not allowed");
            }
            if (!ALLOWED_TABLES.contains(ref)) {
                throw new ResponseStatusException(BAD_REQUEST,
                        "Table '" + ref + "' is not accessible");
            }
        }

        return cleaned;
    }

    /**
     * Wraps validated SQL so table names resolve to safe CTEs instead of the real tables:
     * users never exposes password_hash, and (for SALES_REP) every table is limited to the
     * caller's own rows — the same row-level rule the REST services enforce.
     * CTE names shadow the real tables inside the subquery; validate() already rejects
     * schema-qualified refs, so the AI SQL cannot reach public.* directly.
     */
    public String scope(String validatedSql, long userId, boolean ownRowsOnly) {
        String users = "SELECT id, name, email, role, created_at, updated_at FROM public.users";
        String contacts = "SELECT * FROM public.contacts";
        String deals = "SELECT * FROM public.deals";
        String activities = "SELECT * FROM public.activities";
        if (ownRowsOnly) {
            users += " WHERE id = " + userId;
            contacts += " WHERE assigned_to = " + userId;
            deals += " WHERE assigned_to = " + userId;
            activities += " WHERE created_by = " + userId;
        }
        return "WITH users AS (" + users + "), contacts AS (" + contacts + "), deals AS (" + deals
                + "), activities AS (" + activities + ")\nSELECT * FROM (\n" + validatedSql + "\n) AS ai_q";
    }
}
