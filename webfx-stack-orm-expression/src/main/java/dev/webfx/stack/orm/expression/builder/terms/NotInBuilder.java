package dev.webfx.stack.orm.expression.builder.terms;

import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.terms.NotIn;

/**
 * @author Bruno Salmon
 */
public final class NotInBuilder extends BinaryBooleanExpressionBuilder {

    /** Whether the right side came from the grammar's bare-term path, which only a server term may take. */
    private final boolean bareRightTerm;

    public NotInBuilder(ExpressionBuilder left, ExpressionBuilder right) {
        this(left, right, false);
    }

    public NotInBuilder(ExpressionBuilder left, ExpressionBuilder right, boolean bareRightTerm) {
        super(left, right);
        this.bareRightTerm = bareRightTerm;
    }

    @Override
    protected NotIn newBinaryOperation(Expression left, Expression right) {
        // `not in` takes the right sides `in` takes, and refuses the ones it refuses - see InBuilder.
        if (bareRightTerm)
            InBuilder.requireArrayValuedServerTerm("not in", right);
        return new NotIn(left, right);
    }
}
