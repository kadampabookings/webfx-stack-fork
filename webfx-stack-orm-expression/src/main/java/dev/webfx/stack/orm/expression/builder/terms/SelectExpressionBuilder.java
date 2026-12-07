package dev.webfx.stack.orm.expression.builder.terms;

import dev.webfx.stack.orm.expression.terms.SelectExpression;

/**
 * Builds a subquery used as an expression, from a select or from a union of selects.
 *
 * @author Bruno Salmon
 */
public final class SelectExpressionBuilder extends ExpressionBuilder {
    private final SelectBuilder select; // one of the two is set
    private final UnionBuilder union;

    private SelectExpression selectExpression;

    public SelectExpressionBuilder(SelectBuilder select) {
        this.select = select;
        this.union = null;
    }

    public SelectExpressionBuilder(UnionBuilder union) {
        this.select = null;
        this.union = union;
    }

    @Override
    public SelectExpression build() {
        if (selectExpression == null) {
            // A subquery read as a value holds the columns it was written with, and no id added to them
            if (union != null) {
                union.excludeIdColumn();
                selectExpression = new SelectExpression(union.build());
            } else {
                select.includeIdColumn = false;
                selectExpression = new SelectExpression(select.build());
            }
        }
        return selectExpression;
    }
}
