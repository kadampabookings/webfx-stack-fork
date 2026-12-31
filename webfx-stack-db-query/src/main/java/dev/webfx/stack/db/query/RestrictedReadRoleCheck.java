package dev.webfx.stack.db.query;

import dev.webfx.platform.async.Future;
import dev.webfx.platform.console.Console;

import java.util.Set;
import java.util.TreeSet;

/**
 * Asks the database what the restricted-read role can actually read, and compares it with what
 * {@link ClientReadDenyList} lists for a restricted-read caller. The role is the second control: it is worth
 * something only if it is at least as narrow as the list, and nobody can know that from the configuration.
 *
 * <p>The questions are asked ON the restricted-read connection (the argument is stamped), so they are also
 * the proof that the connection exists, logs in, and is that role.
 *
 * <h3>What makes it fail</h3>
 * <ul>
 *   <li>the connection cannot be opened, or a query on it fails;</li>
 *   <li>the role is a superuser, bypasses row security, or may create roles or databases;</li>
 *   <li>the role holds a table-level privilege on any table, or any privilege that is not {@code SELECT};</li>
 *   <li>the role may {@code SELECT} a column that is not on the restricted-read list.</li>
 * </ul>
 *
 * <p>A role that can read LESS than the list passes: the caller's query fails at the database, which is loud
 * and safe. That is the state a refreshed staging database is in until the grants are re-applied.
 *
 * @author Claude Code
 */
public final class RestrictedReadRoleCheck {

    private RestrictedReadRoleCheck() {}

    // Everything the role holds, whether granted to it, to a role it is a member of, or to PUBLIC:
    // has_*_privilege answers for the current user with inheritance applied, which grant listings do not.
    private static final String ATTRIBUTES_SQL =
        "select current_user::text, rolsuper or rolbypassrls or rolcreaterole or rolcreatedb"
        + " from pg_roles where rolname = current_user";

    private static final String TABLE_PRIVILEGES_SQL =
        "select count(*) from pg_class c join pg_namespace n on n.oid = c.relnamespace"
        + " where n.nspname not in ('pg_catalog', 'information_schema') and c.relkind in ('r', 'p', 'v', 'm', 'f')"
        + " and has_table_privilege(c.oid, 'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER')";

    private static final String COLUMN_WRITES_SQL =
        "select count(*) from pg_attribute a join pg_class c on c.oid = a.attrelid"
        + " join pg_namespace n on n.oid = c.relnamespace"
        + " where n.nspname not in ('pg_catalog', 'information_schema') and c.relkind in ('r', 'p', 'v', 'm', 'f')"
        + " and a.attnum > 0 and not a.attisdropped"
        + " and has_column_privilege(c.oid, a.attnum, 'INSERT, UPDATE, REFERENCES')";

    private static final String READABLE_COLUMNS_SQL =
        "select c.relname::text || '.' || a.attname::text from pg_attribute a join pg_class c on c.oid = a.attrelid"
        + " join pg_namespace n on n.oid = c.relnamespace"
        + " where n.nspname not in ('pg_catalog', 'information_schema') and c.relkind in ('r', 'p', 'v', 'm', 'f')"
        + " and a.attnum > 0 and not a.attisdropped and has_column_privilege(c.oid, a.attnum, 'SELECT')";

    /**
     * @return null when the role is no wider than the list, otherwise what is wrong, in words for a log. Never
     *         fails: a failure of any question is an answer, and it is "not verified".
     */
    public static Future<String> problem(Object dataSourceId) {
        return ask(dataSourceId, ATTRIBUTES_SQL).compose(attributes -> {
            if (attributes.getRowCount() != 1)
                return Future.succeededFuture("the role could not be read from pg_roles");
            if (!Boolean.FALSE.equals(attributes.getValue(0, 1)))
                return Future.succeededFuture("the role " + attributes.getValue(0, 0)
                    + " is a superuser, bypasses row security, or may create roles or databases");
            return ask(dataSourceId, TABLE_PRIVILEGES_SQL).compose(tables -> {
                if (count(tables) != 0)
                    return Future.succeededFuture("the role holds a table-level privilege on " + count(tables)
                        + " table(s); it must hold column-level SELECT only");
                return ask(dataSourceId, COLUMN_WRITES_SQL).compose(writes -> {
                    if (count(writes) != 0)
                        return Future.succeededFuture("the role may write or reference " + count(writes) + " column(s)");
                    return ask(dataSourceId, READABLE_COLUMNS_SQL).map(readable -> {
                        Set<String> listed = ClientReadDenyList.restrictedColumns();
                        Set<String> beyond = new TreeSet<>();
                        for (int row = 0; row < readable.getRowCount(); row++) {
                            String column = String.valueOf((Object) readable.getValue(row, 0)).toLowerCase();
                            if (!listed.contains(column))
                                beyond.add(column);
                        }
                        return beyond.isEmpty() ? null
                            : "the role may read " + beyond.size() + " column(s) that are not listed: " + beyond;
                    });
                });
            });
        }).otherwise(e -> "the restricted-read connection could not be asked: " + e.getMessage());
    }

    private static Future<QueryResult> ask(Object dataSourceId, String sql) {
        // language = null: raw SQL, the server's own. Stamped, so it runs as the role or not at all.
        return QueryService.executeQuery(QueryArgument.builder()
            .setDataSourceId(dataSourceId)
            .setStatement(sql)
            .setRestrictedRead(true)
            .build());
    }

    private static long count(QueryResult result) {
        Object value = result.getRowCount() == 1 ? result.getValue(0, 0) : null;
        return value instanceof Number number ? number.longValue() : -1;
    }

    /**
     * {@link #verifyAndRegister} once BOTH halves are known: the connection (registered from configuration,
     * which loads asynchronously) and the list (declared by the application's boot job). Each of the two
     * calls this when it is done, in whichever order they finish; the first call finds the other half
     * missing and does nothing, the second runs the check.
     */
    public static void verifyWhenBothKnown(Object dataSourceId) {
        if (dev.webfx.stack.db.datasource.RestrictedReadConnection.isRegistered()
            && !ClientReadDenyList.restrictedColumns().isEmpty())
            verifyAndRegister(dataSourceId);
    }

    /**
     * Runs the check and registers its answer as the database-role prerequisite of a restricted-read
     * session. Until this has run and found nothing, no such session may be minted.
     */
    public static Future<Void> verifyAndRegister(Object dataSourceId) {
        return problem(dataSourceId).map(problem -> {
            boolean verified = problem == null;
            ClientReadDenyList.registerRestrictedReadPrerequisite(
                ClientReadDenyList.PREREQUISITE_DATABASE_ROLE, () -> verified);
            Console.log(verified
                ? "🔐 Restricted-read database role verified: it reads nothing beyond the listed columns"
                : "🛑 Restricted-read database role NOT verified - no restricted-read session will be minted: " + problem);
            return null;
        });
    }
}
