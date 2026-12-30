package dev.webfx.stack.orm.domainmodel;

import dev.webfx.stack.orm.domainmodel.lciimpl.CompilerDomainModelReaderImpl;
import dev.webfx.stack.orm.dql.sqlcompiler.ExpressionSqlCompiler;
import dev.webfx.stack.orm.dql.sqlcompiler.ReadMode;
import dev.webfx.stack.orm.dql.sqlcompiler.lci.CompilerDomainModelReader;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlCompiled;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.dbms.DbmsSqlSyntax;
import dev.webfx.stack.orm.expression.terms.DqlStatement;
import dev.webfx.stack.orm.expression.terms.Select;

import java.util.HashMap;
import java.util.Map;

/**
 * @author Bruno Salmon
 */
public final class DataSourceModel implements HasDomainModel {

    private final Object dataSourceId;
    private final DbmsSqlSyntax dbmsSqlSyntax;
    private final DomainModel domainModel;
    private CompilerDomainModelReader compilerDomainModelReader;
    // Bounded, and per data scope — see ScopedCompilationCache for why in both directions, and why neither
    // weak nor soft references are the answer. (Was a plain HashMap keyed on client-chosen text, unbounded.)
    private final ScopedCompilationCache sqlCompiledCache = new ScopedCompilationCache();
    private final ScopedCompilationCache sqlCompiledWithExpressionsCache = new ScopedCompilationCache();

    public DataSourceModel(Object dataSourceId, DbmsSqlSyntax dbmsSqlSyntax, DomainModel domainModel) {
        this.dataSourceId = dataSourceId;
        this.dbmsSqlSyntax = dbmsSqlSyntax;
        this.domainModel = domainModel;
    }

    public Object getDataSourceId() {
        return dataSourceId;
    }

    public DbmsSqlSyntax getDbmsSqlSyntax() {
        return dbmsSqlSyntax;
    }

    @Override
    public DomainModel getDomainModel() {
        return domainModel;
    }

    public CompilerDomainModelReader getCompilerDomainModelReader() {
        if (compilerDomainModelReader == null)
            compilerDomainModelReader = new CompilerDomainModelReaderImpl(getDomainModel());
        return compilerDomainModelReader;
    }

    public SqlCompiled parseAndCompileSelect(String stringSelect) {
        SqlCompiled sqlCompiled = sqlCompiledCache.get(stringSelect);
        //if (sqlCompiled != null) Logger.log("Reusing cached sql compiled! :-)");
        if (sqlCompiled == null)
            sqlCompiledCache.put(stringSelect, sqlCompiled = compileRead(parseStatement(stringSelect), false, null));
        return sqlCompiled;
    }

    public SqlCompiled parseAndCompileSelect(String stringSelect, boolean compileExpressions) {
        return parseAndCompileSelect(stringSelect, compileExpressions, null);
    }

    /**
     * Compiles under a data scope, and caches per scope.
     *
     * <p><b>The token is part of the key, and that is not an optimisation.</b> This cache is keyed by the
     * statement's TEXT, and two callers send identical text — so with scope injected and the key unchanged,
     * the first caller's scope would be baked into the cached SQL and served to the second. That is the same
     * trap as compiling a caller's identity to a literal, one level up, and it fails the same way: silently,
     * and in the direction that hands one member's rows to another.
     *
     * <p>It stays bounded because a token names one of a fixed set of scopes, not one caller — which is the
     * argument for named scopes over predicates assembled per request, showing up here as the reason the
     * cache can exist at all.
     */
    public SqlCompiled parseAndCompileSelect(String stringSelect, boolean compileExpressions, Object scopeToken) {
        ScopedCompilationCache cache = compileExpressions ? sqlCompiledWithExpressionsCache : sqlCompiledCache;
        cache.noteScopeToken(scopeToken);
        String key = ScopedCompilationCache.keyOf(stringSelect, scopeToken);
        SqlCompiled sqlCompiled = cache.get(key);
        if (sqlCompiled == null)
            cache.put(key, sqlCompiled = compileRead(parseStatement(stringSelect), compileExpressions, scopeToken));
        return sqlCompiled;
    }

    /** A read compiled to load entities, under {@code scopeToken} (null: as written, under no scope). */
    private SqlCompiled compileRead(DqlStatement<?> read, boolean compileExpressions, Object scopeToken) {
        return ExpressionSqlCompiler.compileRead(read, scopeToken, ReadMode.entities(compileExpressions), getDbmsSqlSyntax(), getCompilerDomainModelReader());
    }

    public <T> Select<T> parseSelect(String definition) {
        return getDomainModel().parseSelect(definition);
    }


    public SqlCompiled compileSelect(Select<?> select) {
        return compileSelect(select, false);
    }

    public SqlCompiled compileSelect(Select<?> select, boolean compileExpressions) {
        return compileRead(select, compileExpressions, null);
    }

    public String translateQuery(String queryLanguage, String query) {
        if ("DQL".equalsIgnoreCase(queryLanguage))
            return parseAndCompileSelect(query).getSql();
        return query;
    }

    public SqlCompiled parseAndCompileStatement(String statement) {
        SqlCompiled sqlCompiled = sqlCompiledCache.get(statement);
        //if (sqlCompiled != null) Logger.log("Reusing cached sql compiled! :-)");
        if (sqlCompiled == null)
            sqlCompiledCache.put(statement, sqlCompiled = compileStatement(parseStatement(statement)));
        return sqlCompiled;
    }

    public <T> DqlStatement<T> parseStatement(String definition) {
        return getDomainModel().parseStatement(definition);
    }

    public SqlCompiled compileStatement(DqlStatement<?> statement) {
        return ExpressionSqlCompiler.compileStatement(statement, getDbmsSqlSyntax(), getCompilerDomainModelReader());
    }

    /**
     * The first function this statement's SENDER calls that {@code allowed} does not admit, or null when
     * there is none. A call the domain model wrote (a field's own definition) is not judged.
     *
     * <p>For a client's WRITE, which never meets the reader that judges a client's read. A write reads too:
     * {@code update Person set street = interpret_brackets('[email]', 123, 'en') where id = $1} stores
     * another booking's email in a column the writer may read back, so the functions a client may call have
     * to be the same list on both paths. Answered by compiling, for the reason the read path is: the compiler
     * emits a function's name from one place, so the call cannot be phrased past it.
     *
     * <p>Null as well when the statement does not compile for some other reason. That is not a pass: the real
     * compilation is this one with a different reader, fails at the same point, and nothing runs.
     */
    public String firstFunctionCallNotAllowed(DqlStatement<?> statement, java.util.function.Predicate<String> allowed) {
        CompilerDomainModelReader delegate = getCompilerDomainModelReader();
        CompilerDomainModelReader reader = new CompilerDomainModelReader() {
            @Override public String getDomainClassSqlTableName(Object domainClass) { return delegate.getDomainClassSqlTableName(domainClass); }
            @Override public String getDomainClassPrimaryKeySqlColumnName(Object domainClass) { return delegate.getDomainClassPrimaryKeySqlColumnName(domainClass); }
            @Override public String getSymbolSqlColumnName(Object symbolDomainClass, dev.webfx.stack.orm.expression.Expression symbol) { return delegate.getSymbolSqlColumnName(symbolDomainClass, symbol); }
            @Override public Object getSymbolForeignDomainClass(Object symbolDomainClass, dev.webfx.stack.orm.expression.Expression symbol, boolean required) { return delegate.getSymbolForeignDomainClass(symbolDomainClass, symbol, required); }
            @Override public dev.webfx.stack.orm.expression.Expression getDomainClassDefaultForeignFields(Object domainClass) { return delegate.getDomainClassDefaultForeignFields(domainClass); }
            @Override public void checkFunctionCall(String functionName, boolean modelDefined) {
                if (!modelDefined && !allowed.test(functionName))
                    throw new FunctionNotAllowed(functionName);
            }
        };
        try {
            ExpressionSqlCompiler.compileStatement(statement, getDbmsSqlSyntax(), reader);
        } catch (FunctionNotAllowed refused) {
            return refused.functionName;
        } catch (RuntimeException ignored) {
            // Does not compile: see the note above.
        }
        return null;
    }

    private static final class FunctionNotAllowed extends RuntimeException {
        private final String functionName;

        FunctionNotAllowed(String functionName) {
            super(functionName);
            this.functionName = functionName;
        }
    }

    public String translateStatementIfDql(String statementLang, String statementString) {
        if ("DQL".equalsIgnoreCase(statementLang))
            return parseAndCompileStatement(statementString).getSql();
        return statementString;
    }
}
