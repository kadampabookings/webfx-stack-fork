package dev.webfx.stack.orm.expression.terms;

import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.lci.DomainReader;
import dev.webfx.platform.util.Arrays;

import java.util.Collection;

/**
 * {@code x not in ...}, for every right side {@link In} takes.
 *
 * <p>A term of its own and NOT a subclass of {@link In}: code that asks {@code instanceof In} to learn that
 * a condition bounds the rows it matches ({@code id in (1, 2)}) must not hear yes for the condition that
 * matches every other row.
 *
 * @author Bruno Salmon
 */
public final class NotIn<T> extends BinaryBooleanExpression<T> {

    public NotIn(Expression<T> left, Expression<T> right) {
        super(left, " not in ", right, 5);
    }

    @Override
    public Boolean evaluateCondition(Object a, Object b, DomainReader<T> domainReader) {
        if (b instanceof Object[])
            return !Arrays.contains((Object[]) b, a);
        if (b instanceof Collection)
            return !((Collection) b).contains(a);
        return true;
    }
}
