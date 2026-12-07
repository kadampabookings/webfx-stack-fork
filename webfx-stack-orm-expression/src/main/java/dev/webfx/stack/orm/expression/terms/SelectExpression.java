package dev.webfx.stack.orm.expression.terms;

import dev.webfx.extras.type.Type;
import dev.webfx.stack.orm.expression.CollectOptions;
import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.lci.DomainReader;

/**
 * A subquery used as an expression: {@code (select …)}, the right side of {@code x in (select …)}, and -
 * as {@link Exists} - {@code exists(select …)}. What it holds is a {@link Select} or a {@link Union} of
 * selects ({@code x in (select … union select …)}).
 *
 * <p>There is deliberately no accessor returning one select: code that walks a statement has to decide
 * what it does with EVERY branch of a union, and an accessor returning the first would let it read one
 * branch and pass the others unexamined.
 *
 * @author Bruno Salmon
 */
public class SelectExpression<T> extends AbstractExpression<T> {
    protected final DqlStatement<T> query;
    private static int asSeq;
    private As as;

    /** @param query a {@link Select} or a {@link Union} */
    public SelectExpression(DqlStatement<T> query) {
        super(9);
        if (!(query instanceof Select) && !(query instanceof Union))
            throw new IllegalArgumentException("A subquery is a select or a union of selects");
        this.query = query;
    }

    /** The subquery: a {@link Select} or a {@link Union}, and nothing else. */
    public DqlStatement<T> getQuery() {
        return query;
    }

    @Override
    public Type getType() {
        // A union's columns are its first branch's
        Select<T> select = query instanceof Union ? ((Union<T>) query).getFirstSelect() : (Select<T>) query;
        ExpressionArray fields = select.getFields();
        Expression[] expressions = fields.getExpressions();
        return expressions.length == 1 ? expressions[0].getType() : fields.getType();
    }

    @Override
    public Object evaluate(T domainObject, DomainReader<T> domainReader) {
        if (as != null)
            return as.evaluate(domainObject, domainReader);
        throw new UnsupportedOperationException();
    }

    @Override
    public StringBuilder toString(StringBuilder sb) {
        sb.append('(');
        query.toString(sb);
        return sb.append(')');
    }

    @Override
    public void collect(CollectOptions options) {
        if (options.traverseSelect())
            query.collect(options); // a union collects every branch
        else {
            if (as == null)
                as = new As(this, "as" + ++asSeq);
            as.collect(options);
        }
    }
}
