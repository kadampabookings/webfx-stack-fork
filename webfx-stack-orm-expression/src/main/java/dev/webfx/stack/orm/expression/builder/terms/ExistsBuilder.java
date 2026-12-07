package dev.webfx.stack.orm.expression.builder.terms;

import dev.webfx.stack.orm.expression.terms.Exists;

/**
 * @author Bruno Salmon
 */
public final class ExistsBuilder extends ExpressionBuilder {

    private final SelectBuilder select; // one of the two is set
    private final UnionBuilder union;

    private Exists exists;

    public ExistsBuilder(SelectBuilder select) {
        this.select = select;
        this.union = null;
    }

    public ExistsBuilder(UnionBuilder union) {
        this.select = null;
        this.union = union;
    }

    @Override
    public Exists build() {
        if (exists == null)
            exists = new Exists(union != null ? union.build() : select.build());
        return exists;
    }
}
