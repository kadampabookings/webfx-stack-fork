package dev.webfx.stack.orm.dql.sqlcompiler;

import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.CollectOptions;
import dev.webfx.stack.orm.expression.terms.ParameterReference;
import dev.webfx.stack.orm.dql.sqlcompiler.lci.CompilerDomainModelReader;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.CompilationContext;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlBuild;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlClause;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlCompiled;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.dbms.DbmsSqlSyntax;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.dbms.HsqlSyntax;
import dev.webfx.stack.orm.dql.sqlcompiler.terms.*;
import dev.webfx.stack.orm.expression.terms.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * @author Bruno Salmon
 */
public final class ExpressionSqlCompiler {

    /*
     * HOW A STATEMENT IS COMPILED
     *
     * Every public compileXxx below is an ENTRY POINT: it creates the statement's CompilationContext (scope
     * token + parameter slots, see that class) and hands it to the private method of the same name, which
     * does the work. Everything the statement is compiled from - CTE bodies, union branches, subqueries,
     * lateral subqueries - is then compiled with THAT context, passed explicitly. Nothing is remembered
     * between calls and nothing is read off the thread.
     *
     * So: an entry point is the only place a context is created; a private method never creates one; and a
     * part of a statement is never compiled through an entry point (it would get a parameter list of its
     * own, and no scope).
     */

    /** Compiles {@code statement}, a read, under {@code scopeToken}: with that scope's conditions added. */
    public static SqlCompiled compileForScope(DqlStatement statement, Object scopeToken, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions, CompilerDomainModelReader modelReader) {
        CompilationContext context = newContext(statement, scopeToken);
        if (statement instanceof WithSelect)
            return compileWithSelect((WithSelect<?>) statement, context, dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, modelReader);
        if (statement instanceof Union)
            return compileUnion((Union<?>) statement, context, dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, modelReader);
        return compileSelect((Select<?>) statement, context, dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, modelReader);
    }

    /** The context of a statement about to be compiled as a whole. Called by entry points only. */
    private static CompilationContext newContext(DqlStatement<?> statement, Object scopeToken) {
        return new CompilationContext(scopeToken, positionalParameterCount(statement));
    }

    private static final Map<Class<? extends Expression>, AbstractTermSqlCompiler<?>> termCompilers = new HashMap<>();

    static {
        // Registering all term compilers (some can actually compile several term classes).
        registerTermCompilers(
                new ExpressionArraySqlCompiler(),    // ExpressionArray
                new BinaryExpressionSqlCompiler(),   // Divide, Minus, Multiply, Plus
                new BooleanExpressionSqlCompiler(),  // And, Equals, GreaterThan, GreaterThanOrEquals, In, LessThan, LessThanOrEquals, Like, NotEquals, NotLike, Or, All, Any
                new AliasSqlCompiler(),              // Alias, ArgumentAlias
                new CallSqlCompiler(),               // Call
                new DotSqlCompiler(),                // Dot
                new SelectExpressionSqlCompiler(),   // SelectExpression, Exists
                new TernaryExpressionSqlCompiler(),  // TernaryExpression
                new UnaryExpressionSqlCompiler(),    // Array, As, Not
                new OrderedSqlCompiler(),            // Ordered
                new ConstantSqlCompiler(),           // Constant
                new ParameterReferenceSqlCompiler(), // ParameterReference
                new CastSqlCompiler(),               // Cast
                new IdSqlCompiler(),                 // IdExpression
                new ThisSqlCompiler(),               // This
                new CteColumnRefSqlCompiler(),       // CteColumnRef
                new SymbolSqlCompiler()              // Symbol (then extendable using)
        );
    }

    private static void registerTermCompilers(AbstractTermSqlCompiler<?>... termSqlCompilers) {
        for (AbstractTermSqlCompiler<?> expressionSqlCompiler : termSqlCompilers)
            for (Class<? extends Expression> expressionClass : expressionSqlCompiler.getSupportedTermClasses())
                termCompilers.put(expressionClass, expressionSqlCompiler);
    }

    @SafeVarargs
    public static <T extends Expression> void declareCompilableSubclasses(Class<T> superClass, Class<? extends T>... subclasses) {
        AbstractTermSqlCompiler<?> superCompiler = termCompilers.get(superClass);
        for (Class<? extends T> subclass : subclasses)
            termCompilers.put(subclass, superCompiler);
    }

    @SafeVarargs
    public static void declareSymbolSubclasses(Class<? extends Symbol>... symbolSubclasses) {
        declareCompilableSubclasses(Symbol.class, symbolSubclasses);
    }

    /*** Public entry points ***/

    public static SqlCompiled compileStatement(DqlStatement statement, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        if (statement instanceof WithSelect)
            return compileWithSelect((WithSelect) statement, dbmsSyntax, modelReader);
        if (statement instanceof Union)
            return compileUnion((Union) statement, dbmsSyntax, false, false, false, modelReader);
        if (statement instanceof Insert)
            return compileInsert((Insert) statement, dbmsSyntax, modelReader);
        if (statement instanceof Update)
            return compileUpdate((Update) statement, dbmsSyntax, modelReader);
        if (statement instanceof Delete)
            return compileDelete((Delete) statement, dbmsSyntax, modelReader);
        if (statement instanceof Select)
            return compileSelect((Select) statement, dbmsSyntax, false, false, modelReader);
        return null;
    }

    public static SqlCompiled compileWithSelect(WithSelect withSelect, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        return compileWithSelect(withSelect, dbmsSyntax, false, false, false, modelReader);
    }

    public static SqlCompiled compileWithSelect(WithSelect withSelect, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions, CompilerDomainModelReader modelReader) {
        return compileWithSelect(withSelect, newContext(withSelect, null), dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, modelReader);
    }

    private static SqlCompiled compileWithSelect(WithSelect<?> withSelect, CompilationContext context, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions, CompilerDomainModelReader modelReader) {
        // Compile each CTE and build the WITH prefix
        StringBuilder withPrefix = new StringBuilder("with ");
        boolean first = true;
        for (Object cteEntry : withSelect.getCtes()) {
            Object[] cte = (Object[]) cteEntry;
            if (!first) withPrefix.append(", ");
            String cteAlias = (String) cte[0];
            Select<?> cteSelect = (Select<?>) cte[1];
            SqlCompiled cteCompiled = compileSelect(cteSelect, context, dbmsSyntax, false, false, false, modelReader);
            // AS MATERIALIZED forces Postgres to compute the CTE once: PG12+ inlines
            // single-reference CTEs by default, re-executing the body inside any correlated
            // subquery that references it (which defeats a precomputation CTE entirely).
            withPrefix.append(SqlBuild.cteSqlName(cteAlias)).append(cte.length > 2 && Boolean.TRUE.equals(cte[2]) ? " as materialized (" : " as (").append(cteCompiled.getSql()).append(")");
            first = false;
        }
        withPrefix.append(' ');
        // Compile the main select with the same flags as a regular select
        SqlCompiled mainCompiled = compileSelect(withSelect.getMainSelect(), context, dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, modelReader);
        // The CTE bodies and the main select were compiled with one context, so the main select's parameter
        // list IS the statement's: nothing to merge, and nothing that could be merged in the wrong order.
        String combinedSql = withPrefix.toString() + mainCompiled.getSql();
        return new SqlCompiled(combinedSql, mainCompiled.getCountSql(), mainCompiled.getParameterNames(), true,
                null, mainCompiled.getQueryMapping(), mainCompiled.getSqlUncompilableCondition(), mainCompiled.isCacheable(), context.getParameters().getPositionalCount());
    }

    // Union compilation

    public static SqlCompiled compileUnion(Union union, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions, CompilerDomainModelReader modelReader) {
        // Every branch is compiled with the SAME flags so they all emit the same column list
        // (readForeignFields in particular expands foreign display fields into extra columns);
        // the first branch's query mapping then applies to every row of the union result.
        // The first branch's SqlBuild is kept because a union-level order by resolves against it.
        return compileUnion((Union<?>) union, newContext(union, null), dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, modelReader);
    }

    private static SqlCompiled compileUnion(Union<?> union, CompilationContext context, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions, CompilerDomainModelReader modelReader) {
        SqlBuild firstBuild = buildSelect(union.getFirstSelect(), context, dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, null, null, modelReader);
        SqlCompiled firstCompiled = firstBuild.toSqlCompiled(); // freezes the first branch's SQL
        // Branches are parenthesized so a per-branch order by/limit/offset remains valid SQL
        StringBuilder sql = new StringBuilder("(").append(firstCompiled.getSql()).append(')');
        // The statement's one list: every branch is compiled with the same context.
        List<String> allParamNames = firstCompiled.getParameterNames();
        boolean cacheable = firstCompiled.isCacheable();
        for (Object unionEntryObj : union.getUnions()) {
            Object[] unionEntry = (Object[]) unionEntryObj;
            boolean unionAll = (Boolean) unionEntry[0];
            Select<?> branchSelect = (Select<?>) unionEntry[1];
            SqlCompiled branchCompiled = compileSelect(branchSelect, context, dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, modelReader);
            sql.append(unionAll ? " union all (" : " union (").append(branchCompiled.getSql()).append(')');
            cacheable &= branchCompiled.isCacheable();
        }
        if (union.getOrderBy() != null)
            compileUnionOrderBy(union.getOrderBy(), firstBuild, sql.append(" order by "), modelReader);
        return new SqlCompiled(sql.toString(), null, allParamNames, true,
                null, firstCompiled.getQueryMapping(), firstCompiled.getSqlUncompilableCondition(), cacheable, context.getParameters().getPositionalCount());
    }

    /**
     * Compiles the union-level order by. SQL restricts a set-operation order by to OUTPUT columns
     * (names or ordinals) — arbitrary expressions are rejected by Postgres there. So each key is
     * resolved against the first branch's select columns:
     * - a key naming a select-list 'as' alias is emitted as that alias (an output column name);
     * - any other key expression is scratch-compiled in the first branch's context and looked up
     *   among the first branch's select columns, then emitted as the matching column's ordinal.
     * A key matching no select column is an error: the caller must add the expression to the
     * select list of every branch (usually under an 'as' alias) before ordering by it.
     */
    private static void compileUnionOrderBy(ExpressionArray<?> orderBy, SqlBuild firstBuild, StringBuilder sql, CompilerDomainModelReader modelReader) {
        List<String> selectColumns = firstBuild.getSelectColumns();
        boolean first = true;
        for (Expression<?> key : orderBy.getExpressions()) {
            if (!first)
                sql.append(", ");
            first = false;
            Expression<?> operand = key;
            Ordered<?> ordered = key instanceof Ordered ? (Ordered<?>) key : null;
            if (ordered != null)
                operand = ordered.getOperand();
            if (operand instanceof Alias) { // a select-list 'as' alias reference => an output column name
                String aliasName = ((Alias<?>) operand).getName();
                if (selectColumns.stream().noneMatch(column -> column.endsWith(" as " + aliasName)))
                    throw new IllegalArgumentException("Union-level order by alias '" + aliasName + "' is not a select column alias of the first branch");
                sql.append(aliasName);
            } else { // any other expression => must match a select column, emitted as its ordinal
                String operandSql = firstBuild.compileToScratchSqlText(operand, modelReader);
                int ordinal = 0;
                for (int i = 0; i < selectColumns.size(); i++) {
                    String column = selectColumns.get(i);
                    // a column may carry an ' as <alias>' suffix on top of the key expression
                    if (column.equals(operandSql) || column.startsWith(operandSql) && column.substring(operandSql.length()).matches(" as \\w+")) {
                        ordinal = i + 1;
                        break;
                    }
                }
                if (ordinal == 0)
                    throw new IllegalArgumentException("Union-level order by keys must reference selected columns (SQL restriction on set operations) — add '" + operand + "' to the select list of every branch (e.g. under an 'as' alias)");
                sql.append(ordinal);
            }
            if (ordered != null) {
                if (ordered.isAscending())
                    sql.append(" asc");
                else if (ordered.isDescending())
                    sql.append(" desc");
                if (ordered.isNullsFirst())
                    sql.append(" nulls first");
                else if (ordered.isNullsLast())
                    sql.append(" nulls last");
            }
        }
    }

    // Select compilation

    public static SqlCompiled compileSelect(Select select, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, CompilerDomainModelReader modelReader) {
        return compileSelect(select, dbmsSyntax, generateQueryMapping, readForeignFields, false, modelReader);
    }

    public static SqlCompiled compileSelect(Select select, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions, CompilerDomainModelReader modelReader) {
        return compileSelect((Select<?>) select, newContext(select, null), dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, modelReader);
    }

    /**
     * Compiles a select that is PART of a statement already being compiled - a CTE body, a union branch, a
     * lateral subquery - with that statement's context. Not an entry point: public only because SqlBuild, in
     * another package, compiles lateral subqueries through it.
     */
    public static SqlCompiled compileSelect(Select<?> select, CompilationContext context, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions, CompilerDomainModelReader modelReader) {
        return buildSelect(select, context, dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, null, null, modelReader).toSqlCompiled();
    }

    // Insert compilation

    public static SqlCompiled compileInsert(Insert insert, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        return buildInsert(insert, newContext(insert, null), dbmsSyntax, modelReader).toSqlCompiled();
    }

    // Update compilation

    public static SqlCompiled compileUpdate(Update update, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        return buildUpdate(update, newContext(update, null), dbmsSyntax, modelReader).toSqlCompiled();
    }

    // Delete compilation

    public static SqlCompiled compileDelete(Delete delete, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        return buildDelete(delete, newContext(delete, null), dbmsSyntax, modelReader).toSqlCompiled();
    }


     /*** Builds: one SqlBuild per select, all of a statement's sharing its context ***/

     // Select compilation

    public static SqlBuild buildSelect(Select select, Options parentOptions) {
        Options o = parentOptions;
        return buildSelect(select, o.build.getDbmsSyntax(), o.generateQueryMapping, o.readForeignFields, o.compileExpressions, o.build, o.clause, o.modelReader);
    }

    /** A subquery of {@code parent}. Not an entry point: a whole select goes through compileSelect. */
    public static SqlBuild buildSelect(Select select, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions, SqlBuild parent, SqlClause parentClause, CompilerDomainModelReader modelReader) {
        if (parent == null) // it would be given a context of its own: no scope, and its own parameter slots
            throw new IllegalArgumentException("buildSelect builds a subquery and needs its parent build - compile a whole select with compileSelect");
        return buildSelect((Select<?>) select, parent.getContext(), dbmsSyntax, generateQueryMapping, readForeignFields, compileExpressions, parent, parentClause, modelReader);
    }

    private static SqlBuild buildSelect(Select<?> select, CompilationContext context, DbmsSqlSyntax dbmsSyntax, boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions, SqlBuild parent, SqlClause parentClause, CompilerDomainModelReader modelReader) {
        SqlBuild sqlBuild = createSqlOrderBuild(select, SqlClause.SELECT, context, dbmsSyntax, parent, modelReader);
        // If this select's primary domain class came from a CTE alias, override the SQL table name
        if (select.getDomainClassCteAlias() != null)
            sqlBuild.setCteTableName(select.getDomainClassCteAlias());
        // Register any additional FROM entities (multiple FROM and CTE support)
        if (select.getAdditionalFromEntities() != null)
            for (Object entity : select.getAdditionalFromEntities()) {
                Object[] entityArr = (Object[]) entity;
                String alias = (String) entityArr[1];
                if (entityArr.length > 2) {
                    // CTE reference: {domainClass, alias, cteName}. The emitted SQL reads the CTE, not the base
                    // table, and the CTE's own body is a select built through buildCommonSqlOrder — so it is
                    // already tier-checked AND scoped there. Nothing to add here.
                    String cteName = (String) entityArr[2];
                    String realTableName = modelReader.getDomainClassSqlTableName(entityArr[0]);
                    sqlBuild.registerCteFromTable(cteName, realTableName, alias);
                } else {
                    // A plain comma-join additional-FROM base table: `from A a, B b`. B is a second root the
                    // statement reads, but it is registered as a bare table and never gets its own
                    // buildCommonSqlOrder — so neither the tier check at the root nor the row scope reaches it.
                    // Refuse it here (stricter than the root tier: it must be freely public, since nothing
                    // governs a comma-joined entity). Same isCompilingScopeCondition guard as the root check.
                    if (!sqlBuild.isCompilingScopeCondition())
                        ClientReadTier.refuseIfUnreadableAsAdditionalFrom(entityArr[0], sqlBuild.getScopeToken());
                    sqlBuild.registerFromTable(modelReader.getDomainClassSqlTableName(entityArr[0]), alias);
                }
            }
        // Register lateral subqueries
        if (select.getLateralSubqueries() != null)
            for (Object lateral : select.getLateralSubqueries()) {
                Object[] lateralArr = (Object[]) lateral;
                String alias = (String) lateralArr[0];
                Select<?> subquery = (Select<?>) lateralArr[1];
                sqlBuild.registerLateralSubquery(alias, subquery, dbmsSyntax, modelReader);
            }
        sqlBuild.setDistinct(select.isDistinct());
        boolean grouped = select.getGroupBy() != null;
        if (select.isIncludeIdColumn() || select.getFields() == null /* <= because a SQL select must have at least 1 column to read */)
            sqlBuild.addColumnInClause(select.isUseRowNumberAsId() ? null : sqlBuild.getTableAlias(), select.isUseRowNumberAsId() ? "row_number() over ()" : modelReader.getDomainClassPrimaryKeySqlColumnName(select.getDomainClass()), null, null, SqlClause.SELECT, "", grouped, false, true);
        if (select.getFields() != null)
            compileExpression(select.getFields(), new Options(sqlBuild, SqlClause.SELECT, ", ", grouped, generateQueryMapping, readForeignFields, compileExpressions, modelReader));
        if (select.getGroupBy() != null)
            compileExpression(select.getGroupBy(), new Options(sqlBuild, SqlClause.GROUP_BY, ", ", grouped, false, false, modelReader));
        if (select.getHaving() != null)
            compileExpression(select.getHaving(), new Options(sqlBuild, SqlClause.HAVING, ", ", grouped, false, false, modelReader));
        return buildCommonSqlOrder(select, sqlBuild, grouped, dbmsSyntax, parent, parentClause, modelReader);
    }

    private static SqlBuild createSqlOrderBuild(DqlStatement dqlStatement, SqlClause sqlClause, CompilationContext context, DbmsSqlSyntax dbmsSyntax, SqlBuild parent, CompilerDomainModelReader modelReader) {
        return new SqlBuild(parent, context, dqlStatement.getDomainClass(), dqlStatement.getDomainClassAlias(), sqlClause, dbmsSyntax, modelReader);
    }

    /**
     * How many slots the caller's own {@code $n} occupy in the whole statement - every CTE body, every union
     * branch - so that names are numbered above all of them. A branch counting only ITS OWN $n would hand a
     * name a slot another branch already uses.
     */
    private static int positionalParameterCount(DqlStatement<?> statement) {
        if (statement instanceof WithSelect) {
            WithSelect<?> withSelect = (WithSelect<?>) statement;
            List<Select<?>> allSelects = new ArrayList<>();
            for (Object cteEntry : withSelect.getCtes())
                allSelects.add((Select<?>) ((Object[]) cteEntry)[1]);
            allSelects.add(withSelect.getMainSelect());
            return maxPositionalParameterIndex(allSelects);
        }
        if (statement instanceof Union) {
            Union<?> union = (Union<?>) statement;
            List<Select<?>> branches = new ArrayList<>();
            branches.add(union.getFirstSelect());
            for (Object unionEntryObj : union.getUnions())
                branches.add((Select<?>) ((Object[]) unionEntryObj)[1]);
            return maxPositionalParameterIndex(branches);
        }
        return maxPositionalParameterIndex(statement);
    }

    /** The highest {@code $n} across several selects that will share one parameter list. */
    private static int maxPositionalParameterIndex(List<Select<?>> selects) {
        int max = 0;
        for (Select<?> select : selects)
            max = Math.max(max, maxPositionalParameterIndex(select));
        return max;
    }

    /**
     * The highest {@code $n} the statement uses, so that names can be numbered above it.
     *
     * <p>Collected through {@link dev.webfx.stack.orm.expression.Expression#collect}, which every term has to
     * implement to exist, rather than through a walk naming the constructs it expects — a walk that missed one
     * would return a maximum that is too low, and too low is a collision rather than an error.
     */
    private static int maxPositionalParameterIndex(DqlStatement<?> dqlStatement) {
        CollectOptions options = new CollectOptions()
                .setIncludeParameter(true)
                .setTraverseSelect(true)
                // Into everything the other walks treat as one opaque term: a function call's arguments and
                // order by, the operand of an `as`, the lateral subqueries of a nested select. A $n sits in
                // any of them, and one this walk does not reach is a slot handed out twice (which
                // ParameterAllocator now refuses, rather than emits).
                .setTraverseSqlExpressible(true)
                .setFilterPersistentTerms(false);
        if (!(dqlStatement instanceof Select)) {
            // A write. Left at 0 until 2026-12-07, on the argument that it carries parameters in a clause
            // this did not read - the values it sets - so a maximum computed for one would be too low. Too
            // low is what 0 was: `update Document set ref=?r where id=$1` emitted $1 for both. So the clause
            // is read: EVERY clause of a write that can hold an expression is its set clause and the three
            // DqlStatement itself collects (where, order by, limit).
            ExpressionArray<?> setClause = dqlStatement instanceof Update ? ((Update<?>) dqlStatement).getSetClause()
                    : dqlStatement instanceof Insert ? ((Insert<?>) dqlStatement).getSetClause()
                    : null;
            if (setClause != null)
                setClause.collect(options);
            dqlStatement.collect(options);
            return maxPositionalParameterIndex(options);
        }
        Select<?> select = (Select<?>) dqlStatement;
        // EVERY clause of a select that can hold an expression. Compare it against Select's accessors when
        // one is added: a clause missing here yields a maximum that is too low, which is a collision rather
        // than an error, and the collision is silent. getAdditionalFromEntities is deliberately absent - it
        // holds classes, aliases and CTE names, never expressions.
        Expression<?>[] clauses = {
                select.getFields(), select.getGroupBy(), select.getHaving(),
                select.getWhere(), select.getOrderBy(), select.getLimit(), select.getOffset()
        };
        for (Expression<?> clause : clauses)
            if (clause != null)
                clause.collect(options);
        int max = maxPositionalParameterIndex(options);
        // A lateral subquery is a select of its own, reached through none of the clauses above.
        if (select.getLateralSubqueries() != null)
            for (Object lateral : select.getLateralSubqueries())
                max = Math.max(max, maxPositionalParameterIndex((Select<?>) ((Object[]) lateral)[1]));
        return max;
    }

    private static int maxPositionalParameterIndex(CollectOptions options) {
        int max = 0;
        for (Expression<?> term : options.getCollectedTerms())
            if (term instanceof ParameterReference && ((ParameterReference<?>) term).getIndex() > max)
                max = ((ParameterReference<?>) term).getIndex();
        return max;
    }

    private static SqlBuild buildCommonSqlOrder(DqlStatement dqlStatement, SqlBuild sqlBuild, boolean grouped, DbmsSqlSyntax dbmsSyntax, SqlBuild parent, SqlClause parentClause, CompilerDomainModelReader modelReader) {
        // Where the CALLER's own filter starts in the where buffer, so the scope below can parenthesise
        // exactly it and nothing else. Recorded rather than assumed: this clause may already hold text.
        StringBuilder whereBuilder = null;
        int callerWhereStart = -1;
        if (dqlStatement.getWhere() != null) {
            whereBuilder = sqlBuild.prepareAppend(SqlClause.WHERE, "");
            callerWhereStart = whereBuilder.length();
            compileExpression(dqlStatement.getWhere(), new Options(sqlBuild, SqlClause.WHERE, null, grouped, false, false, modelReader));
        }
        // Read tier. Refused at THIS point rather than in the shape read by the guard, for the one shape that
        // escapes that shape: a CTE body or subquery rooted at a class the caller's tier may not root. The
        // guard keys on the statement's single root; this fires once per select the compiler builds, so the
        // Letter in `with l as (select id from Letter) select … from Event` is caught where it is built. Same
        // isCompilingScopeCondition guard as the scope below: a server-authored condition is not a client read.
        // A refusal throws and abandons the compile, so no SQL runs — see ClientReadTier for why it must.
        if (!sqlBuild.isCompilingScopeCondition())
            ClientReadTier.refuseIfUnreadable(dqlStatement.getDomainClass(), sqlBuild.getScopeToken());
        // Data scope. ANDed into the where of EVERY select the compiler builds, which is what makes it reach
        // a subquery, a CTE body and each branch of a union without any of them being named here. Compiled
        // like any other expression, so the denying reader sees every column it touches and its parameters
        // are numbered alongside the caller's rather than spliced in as text.
        Expression<?> scopeCondition = sqlBuild.isCompilingScopeCondition() ? null
            : ClientReadScope.conditionFor(dqlStatement.getDomainClass(), sqlBuild.getScopeToken());
        if (scopeCondition != null) {
            // The row being scoped is recorded before the condition is compiled, so that a 'this' inside it
            // - the term that correlates a subquery back to this row - knows what alias to emit. It cannot
            // read that from the build it is compiled by: inside exists(select Document where person = this)
            // that build is the subquery's, whose compiling class is Document.
            CompilationContext context = sqlBuild.getContext();
            CompilationContext.ScopeRow previousScopeRow = context.enterScopeCondition(dqlStatement.getDomainClass(), sqlBuild.getClassAlias(dqlStatement.getDomainClass(), modelReader));
            try {
                // Parenthesised, exactly as SqlBuild does for a join's predicate: a rule with a top-level
                // `or` appended bare regroups the caller's own where clause, since `<filter> and A or B` is
                // read as `(<filter> and A) or B` - which returns rows the caller's own filter excluded.
                // Unconditional rather than "only when the rule needs it": the join point parenthesises
                // unconditionally too, and a rule that grows a second arm later must not depend on someone
                // noticing that it now does.
                // Refused here too, though at the ROOT a navigating condition compiles to valid and correct
                // SQL: the join is registered before the where that reads it, and when the statement reaches
                // the same entity by two paths the scope binds the one the rule named. Refused anyway,
                // because allowing it here and refusing it at the join point is the worse of both. A rule
                // that navigates would then pass every test whose statement reads the entity as a root and
                // throw the first time some other statement joins it — a defect that ships, and surfaces in
                // whichever query happens to join first. It is also the expensive shape the mechanism warns
                // against: a join added to EVERY read of the entity, evaluated per row.
                int joinCountBefore = sqlBuild.countJoins();
                String scopeSql = sqlBuild.compileToScratchSqlText(scopeCondition, modelReader);
                if (sqlBuild.countJoins() != joinCountBefore)
                    throw new IllegalStateException(SqlBuild.NAVIGATING_SCOPE_REFUSED + " (at the select root)");
                // BOTH sides are parenthesised, and the caller's side is the half this missed until
                // 2026-11-29. SQL binds `and` tighter than `or`, so appending `and (scope)` to a caller
                // filter that has a top-level `or` yields `A or (B and scope)` — the scope constrains the
                // last disjunct only, and `where <anything> or <anything>` reads the whole table. The
                // note below this one had already reasoned the mirror case through for the RULE's own
                // top-level `or` and parenthesised that; the caller's filter is the same regrouping seen
                // from the other side, and it is the one an attacker writes.
                //
                // Wrapped only when a scope is actually appended: with nothing ANDed on, the parentheses
                // would change the emitted SQL of every statement on the server for no gain.
                if (whereBuilder != null && whereBuilder.length() > callerWhereStart) {
                    whereBuilder.insert(callerWhereStart, '(');
                    whereBuilder.append(')');
                }
                sqlBuild.prepareAppend(SqlClause.WHERE, " and ").append('(').append(scopeSql).append(')');
            } finally {
                context.exitScopeCondition(previousScopeRow);
            }
        }
        if (dqlStatement.getOrderBy() != null)
            compileExpression(dqlStatement.getOrderBy(), new Options(sqlBuild, SqlClause.ORDER_BY, ", ", grouped, false, false, modelReader));
        if (dqlStatement.getLimit() != null && dbmsSyntax != HsqlSyntax.get()) // temporary fix
            compileExpression(dqlStatement.getLimit(), new Options(sqlBuild, SqlClause.LIMIT, null, grouped, false, false, modelReader));
        if (dqlStatement instanceof Select<?> select && select.getOffset() != null)
            compileExpression(select.getOffset(), new Options(sqlBuild, SqlClause.OFFSET, null, grouped, false, false, modelReader));
        if (parent != null)
            parent.prepareAppend(parentClause, null).append(sqlBuild.toSql()); // is it the right way?
        dqlStatement.setCacheable(sqlBuild.isCacheable());
        return sqlBuild;
    }

    // Update compilation

    private static SqlBuild buildInsert(Insert insert, CompilationContext context, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        SqlBuild sqlBuild = createSqlOrderBuild(insert, SqlClause.INSERT, context, dbmsSyntax, null, modelReader);
        String primaryKeySqlColumnName = modelReader.getDomainClassPrimaryKeySqlColumnName(insert.getDomainClass());
        sqlBuild.setAutoGeneratedKeyColumnNames(new String[]{primaryKeySqlColumnName});
        Options insertOptions = new Options(sqlBuild, SqlClause.INSERT, ", ", false, false, false, modelReader);
        Options valuesOptions = new Options(sqlBuild, SqlClause.VALUES, ", ", false, false, false, modelReader);
        for (Expression expression : insert.getSetClause().getExpressions()) {
            Equals equals = (Equals) expression;
            compileExpression(equals.getLeft(), insertOptions);
            compileExpression(equals.getRight(), valuesOptions);
        }
        buildCommonSqlOrder(insert, sqlBuild, false, dbmsSyntax, null, null, modelReader);
        if (dbmsSyntax.hasInsertReturningClause())
            sqlBuild.prepareAppend(new Options(sqlBuild, SqlClause.RETURNING, ", ", false, false, false, modelReader)).append(primaryKeySqlColumnName);
        return sqlBuild;
    }

    // Update compilation

    private static SqlBuild buildUpdate(Update update, CompilationContext context, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        SqlBuild sqlBuild = createSqlOrderBuild(update, SqlClause.UPDATE, context, dbmsSyntax, null, modelReader);
        compileExpression(update.getSetClause(), new Options(sqlBuild, SqlClause.UPDATE, ", ", false, false, false, modelReader));
        return buildCommonSqlOrder(update, sqlBuild, false, dbmsSyntax, null, null, modelReader);
    }

    // Delete compilation

    private static SqlBuild buildDelete(Delete delete, CompilationContext context, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        SqlBuild sqlBuild = createSqlOrderBuild(delete, SqlClause.DELETE, context, dbmsSyntax, null, modelReader);
        return buildCommonSqlOrder(delete, sqlBuild, false, dbmsSyntax, null, null, modelReader);
    }

    // Expression compilation

    public static void compileExpression(Expression expression, Options options) {
        Class<? extends Expression> expressionClass = expression.getClass();
        AbstractTermSqlCompiler termSqlCompiler = termCompilers.get(expressionClass);
        if (termSqlCompiler == null) {
            /* J2ME CLDC
            // trying to find the compiler of a super class (ex: DomainField compiler is actually a Term compiler)
            for (Class superClass = expressionClass.getSuperclass(); superClass != null; superClass = superClass.getSuperclass()) {
                termSqlCompiler = termCompilers.get(superClass);
                if (termSqlCompiler != null) {
                    termCompilers.put(expressionClass, termSqlCompiler);
                    break;
                }
            }
            if (termSqlCompiler == null) */
            throw new IllegalArgumentException("Sql not compilable: " + expression);
        }
        termSqlCompiler.compileExpressionToSql(expression, options);
    }

    /*** Helper methods ***/

    public static String toSqlString(String name) {
        if (name == null || name.length() < 2)
            return name;
        StringBuilder sb = new StringBuilder();
        boolean underscoreAllowed = false;
        int i0 = 0, i = 1;
        for (; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isUpperCase(c)) {
                if (underscoreAllowed)
                    sb.append('_');
                for (int j = i0; j < i; j++) {
                    c = name.charAt(j);
                    sb.append(Character.toLowerCase(c));
                }
                underscoreAllowed = c != '_' && i > i0 + 1; // no underscore after an underscore (ex: current_date) or between two consecutive uppercases
                i0 = i;
            }
        }
        if (underscoreAllowed)
            sb.append('_');
        for (int j = i0; j < i; j++)
            sb.append(Character.toLowerCase(name.charAt(j)));
        return sb.toString();
    }
}
