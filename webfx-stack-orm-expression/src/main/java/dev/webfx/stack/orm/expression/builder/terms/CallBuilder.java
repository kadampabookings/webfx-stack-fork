package dev.webfx.stack.orm.expression.builder.terms;

import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.terms.function.Call;

/**
 * @author Bruno Salmon
 */
public final class CallBuilder extends UnaryExpressionBuilder {

    public final String functionName;
    public final ExpressionArrayBuilder orderBy;
    // Whether the argument should be preceded by the `distinct` keyword
    // (parsed from `funcName(distinct expr)`). Only meaningful for aggregate
    // functions — typically `count(distinct …)`.
    public final boolean distinct;
    /**
     * Whether the domain model wrote this call: captured HERE, as the parser reads the text, and not when the
     * call is built. The two moments differ, and the difference was a hole. A builder is built lazily, and a
     * client's can be built for the first time inside a model field's parse: a client alias {@code ... as d},
     * resolved by a field definition that names {@code d}, builds the client's operand while the model's parse
     * is in force. Asked at build time, that call came out as the model's. A builder is constructed by the
     * parser action that reads its text, and a model parse reads only the model's text.
     */
    private final boolean modelDefined = dev.webfx.stack.orm.expression.terms.function.ModelDefinedParsing.isActive();

    public CallBuilder(String functionName) {
        this(functionName, null);
    }

    public CallBuilder(String functionName, ExpressionBuilder operand) {
        this(functionName, operand, null, false);
    }

    public CallBuilder(String functionName, ExpressionBuilder operand, ExpressionArrayBuilder orderBy) {
        this(functionName, operand, orderBy, false);
    }

    public CallBuilder(String functionName, ExpressionBuilder operand, ExpressionArrayBuilder orderBy, boolean distinct) {
        super(operand);
        this.functionName = functionName;
        this.orderBy = orderBy;
        this.distinct = distinct;
    }

    @Override
    protected void propagateDomainClasses() {
        super.propagateDomainClasses();
        if (orderBy != null)
            orderBy.buildingClass = buildingClass;
    }

    @Override
    protected Call newUnaryOperation(Expression operand) {
        return new Call(functionName, operand, orderBy == null ? null : orderBy.build(), distinct, modelDefined);
    }
}
