package dev.webfx.stack.orm.domainmodel.lciimpl;

import dev.webfx.stack.orm.domainmodel.DomainClass;
import dev.webfx.stack.orm.domainmodel.DomainField;
import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.terms.IdExpression;
import dev.webfx.stack.orm.dql.sqlcompiler.lci.CompilerDomainModelReader;
import dev.webfx.stack.orm.domainmodel.DomainModel;

/**
 * @author Bruno Salmon
 */
public final class CompilerDomainModelReaderImpl implements CompilerDomainModelReader {

    private final DomainModel domainModel;

    public CompilerDomainModelReaderImpl(DomainModel domainModel) {
        this.domainModel = domainModel;
    }

    /**
     * The class the compiler was asked about, or a refusal naming what is missing — never null.
     *
     * <p>A statement that names a class the model does not hold used to reach the three callers below with
     * null, and the first of them dereferenced it. The resulting NullPointerException carried the stack's own
     * class and method names ("Cannot invoke DomainClass.getSqlTableName() because the return value of
     * CompilerDomainModelReaderImpl.getDomainClass(Object) is null") and that message is what a client is
     * told, since the interceptor reports the exception text. {@code ParserDomainModelReaderImpl.toDomainClass}
     * next door has thrown an IllegalArgumentException for exactly this since it was written; this is the same
     * answer given by the other half of the pair.
     *
     * <p>Only the PARSER's half was ever reached before, which is why the gap survived: the parser resolves a
     * field against the class, so `select id from Gone` fails there. A statement that resolves no field at all
     * — `select count(1) from Gone` is the one a sweep sends — passes the parser untouched and arrives here.
     * Twenty classes left the domain model on 2026-12-05, and twenty names that used to compile started
     * taking this path on the same day.
     *
     * <p>The two messages differ because the two situations do. A non-null argument the model does not know
     * names something; null means the statement's class was never resolved at all, and saying "Domain class
     * 'null' not found" invites a search for a class called null. Neither message carries a framework class
     * name, a column or a literal.
     */
    private DomainClass getDomainClass(Object domainClass) {
        if (domainClass instanceof DomainClass)
            return (DomainClass) domainClass;
        DomainClass resolved = domainModel.getClass(domainClass);
        if (resolved == null)
            throw new IllegalArgumentException(domainClass == null
                ? "This statement names a class the domain model does not hold"
                : "Domain class '" + domainClass + "' not found in domain model");
        return resolved;
    }

    @Override
    public String getDomainClassSqlTableName(Object domainClass) {
        return getDomainClass(domainClass).getSqlTableName();
    }

    @Override
    public String getDomainClassPrimaryKeySqlColumnName(Object domainClass) {
        return getDomainClass(domainClass).getIdColumnName();
    }

    @Override
    public Object getSymbolForeignDomainClass(Object symbolDomainClass, Expression symbol, boolean required) {
        if (symbol instanceof DomainField)
            return ((DomainField) symbol).getForeignClass();
        return null;
    }

    @Override
    public Expression getDomainClassDefaultForeignFields(Object domainClass) {
        return getDomainClass(domainClass).getForeignFields();
    }

    @Override
    public String getSymbolSqlColumnName(Object symbolDomainClass, Expression symbol) {
        if (symbol instanceof DomainField)
            return ((DomainField) symbol).getSqlColumnName();
        if (symbol instanceof IdExpression)
            return getDomainClassPrimaryKeySqlColumnName(symbolDomainClass);
        return null;
    }
}
