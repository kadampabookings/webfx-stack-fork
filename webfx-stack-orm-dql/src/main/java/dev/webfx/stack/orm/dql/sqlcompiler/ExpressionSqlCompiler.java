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
 * Compiles a parsed DQL statement to SQL.
 *
 * <p><b>Compiling a statement - two entry points, and no other:</b>
 * <ul>
 *   <li>{@link #compileRead} - a select, a union or a with-select, under a scope token and in a
 *       {@link ReadMode};</li>
 *   <li>{@link #compileStatement} - any statement, a write included, to its plain SQL and under no scope.</li>
 * </ul>
 * Each creates the statement's {@link CompilationContext} (scope token + parameter slots, see that class).
 * Everything the statement is made of - CTE bodies, union branches, subqueries, lateral subqueries - is then
 * compiled with THAT context, passed explicitly. Nothing is remembered between calls and nothing is read off
 * the thread. So: an entry point is the only place a context is created, and a part of a statement is never
 * compiled through an entry point (it would get a parameter list of its own, and no scope).
 *
 * <p><b>For the compiler's own packages</b> (public because they are other packages, not because a caller
 * should use them): {@link #compileNestedSelect} and {@link #buildSubquery} compile a part of a statement with
 * its context; {@link #compileExpression} dispatches one term to its term compiler.
 *
 * <p><b>Unrelated to compiling a statement:</b> {@link #declareSymbolSubclasses} lets the domain model have
 * its fields compiled as symbols, and {@link #toSqlString} is the camelCase to snake_case naming rule.
 *
 * @author Bruno Salmon
 */
public final class ExpressionSqlCompiler {

    /*** Entry points ***/

    /**
     * Compiles a read under {@code scopeToken}: every table it reads is tier-checked for that scope and gets
     * that scope's row condition (see {@link SqlBuild}'s admission gate).
     *
     * @param read       a {@link Select}, a {@link Union} or a {@link WithSelect} - anything else is refused
     * @param scopeToken the caller's data scope, as the registered {@link ClientReadScope} and
     *                   {@link ClientReadTier} providers understand it; {@code null} for a statement the
     *                   server wrote itself, which is compiled as written
     */
    public static SqlCompiled compileRead(DqlStatement<?> read, Object scopeToken, ReadMode mode, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        if (!isRead(read))
            throw new IllegalArgumentException("Not a read - only a select, a union or a with-select can be compiled as one: " + read);
        return compileRead(read, newContext(read, scopeToken), mode, dbmsSyntax, modelReader);
    }

    /** True for the three statements that read: a select, a union and a with-select. */
    public static boolean isRead(DqlStatement<?> statement) {
        return statement instanceof Select || statement instanceof Union || statement instanceof WithSelect;
    }

    /**
     * Compiles any statement to its plain SQL, under no scope: a read comes out in {@link ReadMode#SQL_ONLY},
     * a write as an insert, update or delete.
     */
    public static SqlCompiled compileStatement(DqlStatement<?> statement, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        CompilationContext context = newContext(statement, null);
        if (isRead(statement))
            return compileRead(statement, context, ReadMode.SQL_ONLY, dbmsSyntax, modelReader);
        if (statement instanceof Insert)
            return buildInsert((Insert<?>) statement, context, dbmsSyntax, modelReader).toSqlCompiled();
        if (statement instanceof Update)
            return buildUpdate((Update<?>) statement, context, dbmsSyntax, modelReader).toSqlCompiled();
        if (statement instanceof Delete)
            return buildDelete((Delete<?>) statement, context, dbmsSyntax, modelReader).toSqlCompiled();
        throw new IllegalArgumentException("Not a statement this compiler knows: " + statement);
    }

    /** The context of a statement about to be compiled as a whole. Called by the two entry points only. */
    private static CompilationContext newContext(DqlStatement<?> statement, Object scopeToken) {
        return new CompilationContext(scopeToken, positionalParameterCount(statement));
    }

    private static SqlCompiled compileRead(DqlStatement<?> read, CompilationContext context, ReadMode mode, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        if (read instanceof WithSelect)
            return compileWithSelect((WithSelect<?>) read, context, mode, dbmsSyntax, modelReader);
        if (read instanceof Union)
            return compileUnion((Union<?>) read, context, mode, dbmsSyntax, false, modelReader);
        return compileNestedSelect((Select<?>) read, context, mode, dbmsSyntax, modelReader);
    }

    /*** Term compilers ***/

    private static final Map<Class<? extends Expression>, AbstractTermSqlCompiler<?>> termCompilers = new HashMap<>();

    static {
        // Registering all term compilers (some can actually compile several term classes).
        registerTermCompilers(
                new ExpressionArraySqlCompiler(),    // ExpressionArray
                new BinaryExpressionSqlCompiler(),   // Divide, Minus, Multiply, Plus
                new BooleanExpressionSqlCompiler(),  // And, Equals, GreaterThan, GreaterThanOrEquals, In, LessThan, LessThanOrEquals, Like, NotEquals, NotIn, NotLike, Or, All, Any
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
    private static <T extends Expression> void declareCompilableSubclasses(Class<T> superClass, Class<? extends T>... subclasses) {
        AbstractTermSqlCompiler<?> superCompiler = termCompilers.get(superClass);
        for (Class<? extends T> subclass : subclasses)
            termCompilers.put(subclass, superCompiler);
    }

    /** Has subclasses of {@link Symbol} (the domain model's fields) compiled as symbols are. */
    @SafeVarargs
    public static void declareSymbolSubclasses(Class<? extends Symbol>... symbolSubclasses) {
        declareCompilableSubclasses(Symbol.class, symbolSubclasses);
    }

    /**
     * The columns a CTE body returns that are the columns of the table it selects from, by SQL name: what a
     * path may start from on the CTE's row (see SqlBuild.addJoinCondition).
     *
     * <p>Read from the statement and deliberately narrow - a column is the table's only when the body is ONE
     * select, of a table, ungrouped, and the column is a persistent field of the selected row written as it
     * stands. Nothing is the table's in a union (a branch fills a column by position, whatever the first
     * branch named it), in a select of another CTE, or under a group by; and a name the body also gives to
     * an 'as' column is nobody's. Narrow is the safe side: a column left out costs a refused path, which
     * the author moves into the body.
     */
    private static java.util.Set<String> tableColumnsOf(Object cteBody, CompilerDomainModelReader modelReader) {
        java.util.Set<String> columns = new java.util.HashSet<>();
        if (!(cteBody instanceof Select))
            return columns;
        Select<?> select = (Select<?>) cteBody;
        if (select.getDomainClassCteAlias() != null || select.getGroupBy() != null || select.getFields() == null)
            return columns;
        java.util.Set<String> aliases = new java.util.HashSet<>();
        for (Expression<?> field : select.getFields().getExpressions()) {
            if (field instanceof As)
                aliases.add(((As<?>) field).getAlias().toLowerCase());
            else if (field instanceof Symbol) {
                Symbol<?> symbol = (Symbol<?>) field;
                if (symbol.getExpression() != null) // a computed field, returned under its own name
                    aliases.add(symbol.getName().toLowerCase());
                else {
                    String column = modelReader.getSymbolSqlColumnName(select.getDomainClass(), symbol);
                    if (column != null)
                        columns.add(column);
                }
            }
        }
        columns.removeIf(column -> aliases.contains(column.toLowerCase())); // Postgres folds an unquoted name
        return columns;
    }

    /*** The three reads ***/

    private static SqlCompiled compileWithSelect(WithSelect<?> withSelect, CompilationContext context, ReadMode mode, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        // Compile each CTE and build the WITH prefix
        StringBuilder withPrefix = new StringBuilder("with ");
        boolean first = true;
        for (Object cteEntry : withSelect.getCtes()) {
            Object[] cte = (Object[]) cteEntry;
            if (!first) withPrefix.append(", ");
            String cteAlias = (String) cte[0];
            // The body is a select or a union of selects; anything else is refused by the cast. A union's
            // branches are each compiled as a CTE body is - to SQL alone, holding no column twice.
            SqlCompiled cteCompiled = cte[1] instanceof Union
                    ? compileUnion((Union<?>) cte[1], context, ReadMode.SQL_ONLY, dbmsSyntax, true, modelReader)
                    : buildSelect((Select<?>) cte[1], context, ReadMode.SQL_ONLY, dbmsSyntax, null, null, true, modelReader).toSqlCompiled();
            context.declareCteTableColumns(SqlBuild.cteSqlName(cteAlias), tableColumnsOf(cte[1], modelReader));
            // AS MATERIALIZED forces Postgres to compute the CTE once: PG12+ inlines
            // single-reference CTEs by default, re-executing the body inside any correlated
            // subquery that references it (which defeats a precomputation CTE entirely).
            withPrefix.append(SqlBuild.cteSqlName(cteAlias)).append(cte.length > 2 && Boolean.TRUE.equals(cte[2]) ? " as materialized (" : " as (").append(cteCompiled.getSql()).append(")");
            first = false;
        }
        withPrefix.append(' ');
        // The main select is compiled in the statement's mode; a CTE body, above, to its SQL alone
        SqlCompiled mainCompiled = compileNestedSelect(withSelect.getMainSelect(), context, mode, dbmsSyntax, modelReader);
        // The CTE bodies and the main select were compiled with one context, so the main select's parameter
        // list IS the statement's: nothing to merge, and nothing that could be merged in the wrong order.
        String combinedSql = withPrefix.toString() + mainCompiled.getSql();
        return new SqlCompiled(combinedSql, mainCompiled.getCountSql(), mainCompiled.getParameterNames(), true,
                null, mainCompiled.getQueryMapping(), mainCompiled.getSqlUncompilableCondition(), mainCompiled.isCacheable(), context.getParameters().getPositionalCount());
    }

    /**
     * A union that is a statement, or the body of a CTE. (One met inside an expression is {@link #buildSubquery}.)
     *
     * @param namedResult true for a CTE body - see {@link #buildSelect(Select, CompilationContext, ReadMode, DbmsSqlSyntax, SqlBuild, SqlClause, boolean, CompilerDomainModelReader)}
     */
    private static SqlCompiled compileUnion(Union<?> union, CompilationContext context, ReadMode mode, DbmsSqlSyntax dbmsSyntax, boolean namedResult, CompilerDomainModelReader modelReader) {
        // Every branch is compiled in the SAME mode so they all emit the same column list (reading foreign
        // fields in particular expands foreign display fields into extra columns); the first branch's query
        // mapping then applies to every row of the union result.
        // The first branch's SqlBuild is kept because a union-level order by resolves against it.
        SqlBuild firstBuild = buildSelect(union.getFirstSelect(), context, mode, dbmsSyntax, null, null, namedResult, modelReader);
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
            SqlCompiled branchCompiled = buildSelect(branchSelect, context, mode, dbmsSyntax, null, null, namedResult, modelReader).toSqlCompiled();
            sql.append(unionAll ? " union all (" : " union (").append(branchCompiled.getSql()).append(')');
            cacheable &= branchCompiled.isCacheable();
        }
        if (union.getOrderBy() != null)
            compileUnionOrderBy(union, firstBuild, sql.append(" order by "), modelReader);
        return new SqlCompiled(sql.toString(), null, allParamNames, true,
                null, firstCompiled.getQueryMapping(), firstCompiled.getSqlUncompilableCondition(), cacheable, context.getParameters().getPositionalCount());
    }

    /**
     * Compiles the union-level order by. SQL restricts a set-operation order by to OUTPUT columns
     * (names or ordinals) — arbitrary expressions are rejected by Postgres there. So each key is
     * resolved against the first branch's select columns:
     * - a key naming a select-list 'as' alias is emitted as that alias (an output column name) - or, where
     *   the branch's SQL does not carry the alias (a subquery operand's select list is emitted without its
     *   'as' names), as the ordinal of the column the alias was given to;
     * - any other key expression is scratch-compiled in the first branch's context and looked up
     *   among the first branch's select columns, then emitted as the matching column's ordinal.
     * A key matching no select column is an error: the caller must add the expression to the
     * select list of every branch (usually under an 'as' alias) before ordering by it.
     */
    private static void compileUnionOrderBy(Union<?> union, SqlBuild firstBuild, StringBuilder sql, CompilerDomainModelReader modelReader) {
        ExpressionArray<?> orderBy = union.getOrderBy();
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
            Expression<?> aliased = null; // what an alias the SQL does not carry was given to
            if (operand instanceof Alias) { // a select-list 'as' alias reference => an output column name
                String aliasName = ((Alias<?>) operand).getName();
                if (selectColumns.stream().noneMatch(column -> column.endsWith(" as " + aliasName))) {
                    ExpressionArray<?> fields = union.getFirstSelect().getFields();
                    if (fields != null)
                        for (Expression<?> field : fields.getExpressions())
                            if (field instanceof As && aliasName.equals(((As<?>) field).getAlias()))
                                aliased = ((As<?>) field).getOperand();
                    if (aliased == null)
                        throw new IllegalArgumentException("Union-level order by alias '" + aliasName + "' is not a select column alias of the first branch");
                }
            }
            if (operand instanceof Alias && aliased == null)
                sql.append(((Alias<?>) operand).getName());
            else { // any other expression => must match a select column, emitted as its ordinal
                if (aliased != null)
                    operand = aliased;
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

    /**
     * Compiles a select that is PART of a statement already being compiled - a CTE body, a union branch, a
     * lateral subquery, or the whole of a statement that is one select - with that statement's context. Not
     * an entry point: public only because SqlBuild, in another package, compiles lateral subqueries through
     * it. A caller with a statement and no context wants {@link #compileRead}.
     */
    public static SqlCompiled compileNestedSelect(Select<?> select, CompilationContext context, ReadMode mode, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        return buildSelect(select, context, mode, dbmsSyntax, null, null, false, modelReader).toSqlCompiled();
    }

    /*** Builds: one SqlBuild per select, all of a statement's sharing its context ***/

    /**
     * One select of a subquery: built with the context of the build that expression belongs to, in the mode
     * the expression was being compiled with, and appended to that build's clause.
     */
    private static SqlBuild buildSelect(Select<?> select, Options parentOptions) {
        Options o = parentOptions;
        if (o.build == null) // it would be given a context of its own: no scope, and its own parameter slots
            throw new IllegalArgumentException("buildSelect builds a subquery and needs its parent build - compile a whole read with compileRead");
        ReadMode mode = ReadMode.of(o.generateQueryMapping, o.readForeignFields, o.compileExpressions);
        return buildSelect(select, o.build.getContext(), mode, o.build.getDbmsSyntax(), o.build, o.clause, false, o.modelReader);
    }

    /**
     * A subquery met while compiling an expression - {@code (…)}, {@code in (…)}, {@code exists(…)} - which is
     * a select or a union of selects. Each branch of a union is built exactly as a lone subquery is, by
     * {@link #buildSelect(Select, Options)}: its own build, its own root admitted through
     * {@code SqlBuild.admitToFrom} and so tier-checked and scoped on its own, the statement's one context.
     * Nothing about a branch is decided here, which is what keeps a union from being a way round any of it.
     * For the term compilers; not an entry point.
     */
    public static void buildSubquery(DqlStatement<?> query, Options parentOptions) {
        if (query instanceof Select) {
            buildSelect((Select<?>) query, parentOptions);
            return;
        }
        Union<?> union = (Union<?>) query; // a subquery is one or the other (SelectExpression): anything else fails here
        Options o = parentOptions;
        if (o.build == null)
            throw new IllegalArgumentException("buildSubquery builds a subquery and needs its parent build - compile a whole read with compileRead");
        // Each branch appends its own SQL to the parent's clause (buildCommonSqlOrder); the brackets and the
        // keyword are appended around it. Branches are parenthesised so that one's own order by/limit is valid SQL.
        o.build.prepareAppend(o.clause, null).append('(');
        SqlBuild firstBuild = buildSelect(union.getFirstSelect(), o);
        o.build.prepareAppend(o.clause, null).append(')');
        for (Object[] unionEntry : union.getUnions()) {
            o.build.prepareAppend(o.clause, null).append((Boolean) unionEntry[0] ? " union all (" : " union (");
            buildSelect((Select<?>) unionEntry[1], o);
            o.build.prepareAppend(o.clause, null).append(')');
        }
        if (union.getOrderBy() != null)
            compileUnionOrderBy(union, firstBuild, o.build.prepareAppend(o.clause, null).append(" order by "), o.modelReader);
    }

    /**
     * @param namedResult true for a CTE body: a select whose columns are read BY NAME by the rest of the
     *                    statement, so it must not hold the same column twice (see the select list below)
     */
    private static SqlBuild buildSelect(Select<?> select, CompilationContext context, ReadMode mode, DbmsSqlSyntax dbmsSyntax, SqlBuild parent, SqlClause parentClause, boolean namedResult, CompilerDomainModelReader modelReader) {
        SqlBuild sqlBuild = createSqlOrderBuild(select, SqlClause.SELECT, context, dbmsSyntax, parent, modelReader);
        // If this select's primary domain class came from a CTE alias, override the SQL table name
        if (select.getDomainClassCteAlias() != null)
            sqlBuild.setCteTableName(select.getDomainClassCteAlias());
        // Register any additional FROM entities (multiple FROM and CTE support)
        if (select.getAdditionalFromEntities() != null)
            for (Object entity : select.getAdditionalFromEntities()) {
                Object[] entityArr = (Object[]) entity;
                String alias = (String) entityArr[1];
                if (entityArr.length > 2) // a CTE read by name: {domainClass, alias, cteName}
                    sqlBuild.registerCteFromTable((String) entityArr[2], entityArr[0], alias, modelReader);
                else // a further base table: `from A a, B b`
                    sqlBuild.registerFromTable(entityArr[0], alias, modelReader);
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
        sqlBuild.setSelectFields(select.getFields());
        sqlBuild.setGroupBy(select.getGroupBy());
        // The select list: the id column the compiler adds, then the fields the statement wrote.
        boolean implicitId = select.isIncludeIdColumn() || select.getFields() == null /* <= because a SQL select must have at least 1 column to read */;
        Runnable addImplicitId = () -> sqlBuild.addColumnInClause(select.isUseRowNumberAsId() ? null : sqlBuild.getTableAlias(), select.isUseRowNumberAsId() ? "row_number() over ()" : modelReader.getDomainClassPrimaryKeySqlColumnName(select.getDomainClass()), null, null, SqlClause.SELECT, "", grouped, false, true);
        Options fieldsOptions = new Options(sqlBuild, SqlClause.SELECT, ", ", grouped, mode.isGenerateQueryMapping(), mode.isReadForeignFields(), mode.isCompileExpressions(), modelReader);
        if (namedResult && implicitId && select.getFields() != null) {
            // A CTE body that itself selects `id` would hold the id column twice, and Postgres refuses any
            // read of a name the CTE holds twice ("column reference is ambiguous"). So the added id is left
            // out when the fields already emit that very column. Decided on the SQL the two compile to and
            // not on the expressions, because `id`, `d.id` and a model field mapped to the key are three
            // expressions for one column. A CTE body with no such duplicate compiles to the SQL it always
            // has. (History: H-13.)
            String fieldsSql = sqlBuild.compileSelectListAside(() -> compileExpression(select.getFields(), fieldsOptions));
            String idSql = sqlBuild.compileSelectListAside(addImplicitId);
            if (!SqlBuild.splitSelectColumns(fieldsSql).contains(idSql))
                sqlBuild.prepareAppend(SqlClause.SELECT, "").append(idSql);
            if (!fieldsSql.isEmpty())
                sqlBuild.prepareAppend(SqlClause.SELECT, ", ").append(fieldsSql);
        } else {
            if (implicitId)
                addImplicitId.run();
            if (select.getFields() != null)
                compileExpression(select.getFields(), fieldsOptions);
        }
        if (select.getGroupBy() != null)
            compileExpression(select.getGroupBy(), new Options(sqlBuild, SqlClause.GROUP_BY, ", ", grouped, false, false, modelReader));
        if (select.getHaving() != null)
            compileExpression(select.getHaving(), new Options(sqlBuild, SqlClause.HAVING, ", ", grouped, false, false, modelReader));
        return buildCommonSqlOrder(select, sqlBuild, grouped, dbmsSyntax, parent, parentClause, modelReader);
    }

    private static SqlBuild createSqlOrderBuild(DqlStatement<?> dqlStatement, SqlClause sqlClause, CompilationContext context, DbmsSqlSyntax dbmsSyntax, SqlBuild parent, CompilerDomainModelReader modelReader) {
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
            int max = maxPositionalParameterIndex(withSelect.getMainSelect());
            for (Object cteEntry : withSelect.getCtes()) // each body a select or a union: counted as a statement is
                max = Math.max(max, positionalParameterCount((DqlStatement<?>) ((Object[]) cteEntry)[1]));
            return max;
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
            // A write. It carries parameters in a clause DqlStatement.collect does not read - the values it
            // sets - so that clause is read here as well: EVERY clause of a write that can hold an expression
            // is its set clause and the three DqlStatement itself collects (where, order by, limit). A count
            // that is too low is `update Document set ref=?r where id=$1` emitting $1 for both.
            // (History: H-09.)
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

    private static SqlBuild buildCommonSqlOrder(DqlStatement<?> dqlStatement, SqlBuild sqlBuild, boolean grouped, DbmsSqlSyntax dbmsSyntax, SqlBuild parent, SqlClause parentClause, CompilerDomainModelReader modelReader) {
        if (dqlStatement.getWhere() != null)
            compileExpression(dqlStatement.getWhere(), new Options(sqlBuild, SqlClause.WHERE, null, grouped, false, false, modelReader));
        // The select's own entity is admitted to the statement: tier-checked, and its scope condition
        // compiled - see SqlBuild.admitToFrom, the one gate every table read passes. Here and not before the
        // WHERE above, so that the condition's parameters are numbered after the caller's.
        String scopeSql = sqlBuild.admitRoot(modelReader);
        // ANDed onto the where of EVERY select the compiler builds, which is what makes it reach a subquery, a
        // CTE body and each branch of a union without any of them being named here. How it is rendered
        // against the caller's own filter - both sides parenthesised - is SqlClauses.where.
        if (scopeSql != null)
            sqlBuild.andWhere(scopeSql);
        sqlBuild.setOrderBy(dqlStatement.getOrderBy());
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

    /*** The three writes ***/

    private static SqlBuild buildInsert(Insert<?> insert, CompilationContext context, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        SqlBuild sqlBuild = createSqlOrderBuild(insert, SqlClause.INSERT, context, dbmsSyntax, null, modelReader);
        String primaryKeySqlColumnName = modelReader.getDomainClassPrimaryKeySqlColumnName(insert.getDomainClass());
        sqlBuild.setAutoGeneratedKeyColumnNames(new String[]{primaryKeySqlColumnName});
        Options insertOptions = new Options(sqlBuild, SqlClause.INSERT, ", ", false, false, false, modelReader);
        Options valuesOptions = new Options(sqlBuild, SqlClause.VALUES, ", ", false, false, false, modelReader);
        for (Expression<?> expression : insert.getSetClause().getExpressions()) {
            Equals<?> equals = (Equals<?>) expression;
            compileExpression(equals.getLeft(), insertOptions);
            compileExpression(equals.getRight(), valuesOptions);
        }
        buildCommonSqlOrder(insert, sqlBuild, false, dbmsSyntax, null, null, modelReader);
        if (dbmsSyntax.hasInsertReturningClause())
            sqlBuild.prepareAppend(new Options(sqlBuild, SqlClause.RETURNING, ", ", false, false, false, modelReader)).append(primaryKeySqlColumnName);
        return sqlBuild;
    }

    private static SqlBuild buildUpdate(Update<?> update, CompilationContext context, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        SqlBuild sqlBuild = createSqlOrderBuild(update, SqlClause.UPDATE, context, dbmsSyntax, null, modelReader);
        compileExpression(update.getSetClause(), new Options(sqlBuild, SqlClause.UPDATE, ", ", false, false, false, modelReader));
        return buildCommonSqlOrder(update, sqlBuild, false, dbmsSyntax, null, null, modelReader);
    }

    private static SqlBuild buildDelete(Delete<?> delete, CompilationContext context, DbmsSqlSyntax dbmsSyntax, CompilerDomainModelReader modelReader) {
        SqlBuild sqlBuild = createSqlOrderBuild(delete, SqlClause.DELETE, context, dbmsSyntax, null, modelReader);
        return buildCommonSqlOrder(delete, sqlBuild, false, dbmsSyntax, null, null, modelReader);
    }

    /*** Expressions ***/

    /** Compiles one term into the clause {@code options} names, through the term compiler of its class. */
    @SuppressWarnings({"rawtypes", "unchecked"}) // the map pairs each term class with a compiler of that class
    public static void compileExpression(Expression<?> expression, Options options) {
        AbstractTermSqlCompiler termSqlCompiler = termCompilers.get(expression.getClass());
        if (termSqlCompiler == null) // a term class nobody registered or declared: see declareSymbolSubclasses
            throw new IllegalArgumentException("Sql not compilable: " + expression);
        termSqlCompiler.compileExpressionToSql(expression, options);
    }

    /*** Naming ***/

    /** The SQL name of a domain name: {@code camelCase} to {@code camel_case}. */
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
