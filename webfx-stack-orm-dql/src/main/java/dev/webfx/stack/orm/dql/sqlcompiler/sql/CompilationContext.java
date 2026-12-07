package dev.webfx.stack.orm.dql.sqlcompiler.sql;

import java.util.HashSet;
import java.util.Set;

/**
 * What is true of ONE statement for the whole of its compilation, whichever part of it is being compiled.
 *
 * <p>A statement is compiled by several {@link SqlBuild}s: one per select, nested for a subquery, and
 * side by side - each with no parent - for a CTE body, a union branch or a lateral subquery. Every one of
 * them holds the same context, handed to it when it is created (a child takes its parent's). So what belongs
 * to the statement lives here, once, and what belongs to a select (its tables, joins, clauses) lives on its
 * build.
 *
 * <p><b>Why an object passed along, and not a thread-local or a field on the root build</b> - which is what
 * this was until 2026-12-07. The scope token and the parameter list were thread-locals, opened and closed
 * around each entry point, and joined by any root build that found one open; the rest sat on the root build
 * and was reached through the parent chain, which a CTE body or a lateral does not have. Each arrangement
 * needed its own rule for "which builds are one statement", and each rule had been wrong at least once: a
 * list of names per root, a lateral whose names were dropped, a write that opened no list at all. Here the
 * rule is one line - a build has the context it was created with - and a build created without one cannot
 * compile.
 *
 * <p><b>Adding statement-wide state</b>: put it here. If you are about to add a field to SqlBuild and read
 * it through the parent chain, or a static to remember something between two calls, it belongs here.
 *
 * <p>Not thread-safe, and need not be: a context is created by a compile entry point, used on that thread
 * and dropped when the entry point returns. Nothing of it is kept in the {@link SqlCompiled} but the
 * parameter names.
 *
 * @author Bruno Salmon
 */
public final class CompilationContext {

    /**
     * Which data scope the statement is compiled for: the opaque token the read-scope rules and the read
     * tier are asked with (see ClientReadScope, ClientReadTier). Null for a statement that is not a client
     * read - a server-origin statement, or any write - which is compiled with no scope at all.
     */
    private final Object scopeToken;
    private final ParameterAllocator parameters;
    /**
     * Every alias the statement's author WROTE, anywhere in it. A generated alias ({@code t1}, {@code j2})
     * avoids all of them - see SqlBuild.generateAlias. Statement-wide since this class exists (2026-12-07),
     * which is the one thing that changed the SQL emitted: it was kept per root build before, so a lateral
     * subquery numbered its table {@code t1} under an outer {@code Document t1} and shadowed it. A generated
     * alias now skips a name written in ANOTHER root of the statement too (a CTE body, a union branch).
     */
    private final Set<String> userAliases = new HashSet<>();
    /** Non-null exactly while a scope condition is being compiled: the row it filters. */
    private ScopeRow scopeRow;

    public CompilationContext(Object scopeToken, int positionalParameterCount) {
        this.scopeToken = scopeToken;
        this.parameters = new ParameterAllocator(positionalParameterCount);
    }

    public Object getScopeToken() {
        return scopeToken;
    }

    public ParameterAllocator getParameters() {
        return parameters;
    }

    public Set<String> getUserAliases() {
        return userAliases;
    }

    /**
     * The row a data scope condition is filtering: the domain class the condition was parsed against and the
     * SQL alias it is being applied at. It is what {@code this} compiles to inside the condition, and it is
     * here rather than on a build because a subquery of the condition is compiled by a build of its own,
     * whose compiling class is the subquery's entity.
     */
    public static final class ScopeRow {
        private final Object domainClass;
        private final String sqlAlias;

        private ScopeRow(Object domainClass, String sqlAlias) {
            this.domainClass = domainClass;
            this.sqlAlias = sqlAlias;
        }

        public Object getDomainClass() {
            return domainClass;
        }

        public String getSqlAlias() {
            return sqlAlias;
        }
    }

    /**
     * Marks the start of a scope condition's compilation, and returns what to hand back to
     * {@link #exitScopeCondition} - in a finally. While one is being compiled:
     * <ul>
     *   <li>{@code this} has a referent ({@link #getScopeRow()});</li>
     *   <li>nothing is scoped or tier-checked a second time ({@link #isCompilingScopeCondition()}): a
     *       condition is server-authored and already says exactly what it means, so the entities its
     *       subqueries and joins name are read as written - which also makes a cyclic set of conditions
     *       (person reaching document reaching person) terminate instead of recursing;</li>
     *   <li>an alias the condition declares never takes a name already visible (SqlBuild.declareUserAlias).</li>
     * </ul>
     */
    public ScopeRow enterScopeCondition(Object rowDomainClass, String rowSqlAlias) {
        ScopeRow previous = scopeRow;
        scopeRow = new ScopeRow(rowDomainClass, rowSqlAlias);
        return previous;
    }

    /**
     * Steps OUT of the scope condition being compiled, if any, for a part of it that is a select in its own
     * right with no parent build - a full-select lateral subquery. Returns what to hand back to
     * {@link #exitScopeCondition}, in a finally.
     *
     * <p>Such a select is scoped and tier-checked like any other, and {@code this} is refused in it. That is
     * what it got when this state was kept per root build, and it is kept on purpose: with no parent, the
     * lateral numbers its tables from {@code t1} again, so a {@code this} inside it that emitted the scoped
     * row's alias could name the lateral's own table instead ({@code where t1.person_id=t1.id}).
     */
    public ScopeRow suspendScopeCondition() {
        ScopeRow previous = scopeRow;
        scopeRow = null;
        return previous;
    }

    public void exitScopeCondition(ScopeRow previous) {
        scopeRow = previous;
    }

    public boolean isCompilingScopeCondition() {
        return scopeRow != null;
    }

    /** Null outside a scope condition, which is what makes {@code this} refuse to compile there. */
    public ScopeRow getScopeRow() {
        return scopeRow;
    }
}
