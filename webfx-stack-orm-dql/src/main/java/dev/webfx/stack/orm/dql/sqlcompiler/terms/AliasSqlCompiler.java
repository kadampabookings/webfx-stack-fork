package dev.webfx.stack.orm.dql.sqlcompiler.terms;

import dev.webfx.extras.type.Type;
import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.terms.Alias;
import dev.webfx.stack.orm.expression.terms.function.ArgumentAlias;
import dev.webfx.stack.orm.expression.terms.function.DomainClassType;

/**
 * @author Bruno Salmon
 */
public final class AliasSqlCompiler extends AbstractTermSqlCompiler<Alias> {

    public AliasSqlCompiler() {
        super(Alias.class, ArgumentAlias.class);
    }

    @Override
    public void compileExpressionToSql(Alias e, Options o) {
        if (e instanceof ArgumentAlias) // called during inline function SQL compilation
            compileChildExpressionToSql((Expression<?>) ((ArgumentAlias) e).getArgument(), o);
        else { // Standard alias, called only when alone (not followed by dot since Dot manages this case)
            // And if the alias actually refers to a domain class (ex: DocumentLine dl), we add the primary key
            // column name (ex: DQL "order by dl" will be translated to SQL "order by dl.id")
            Type type = e.getType();
            boolean isRow = type == null || type instanceof DomainClassType; // null type also indicates this case
            if (isRow) {
                o.build.getDeclaredSqlAlias(e.getName()); // refuses a lateral's use of a name not declared yet
                String sqlAlias = o.build.getRowSqlAlias(e.getName(), e.getDomainClass(), o.modelReader);
                if (sqlAlias != null) {
                    o.build.prepareAppend(o).append(sqlAlias).append('.').append(o.modelReader.getDomainClassPrimaryKeySqlColumnName(e.getDomainClass()));
                    return;
                }
            }
            // Otherwise it is an 'as' name of the select list, such as DQL "exists(select ...) as present". DQL
            // "order by present" is translated to SQL "order by present", and "group by present" to its position;
            // anywhere else the expression is repeated - see SqlBuild, "THE 'AS' NAMES OF THE SELECT LIST".
            String keySql = o.build.getOutputKeySql(e, o.clause);
            if (keySql != null)
                o.build.prepareAppend(o).append(keySql);
            else {
                Expression<?> expression = o.build.getOutputExpression(e.getName());
                o.build.prepareAppend(o).append('(');
                o.build.compileOnSelectRow(() ->
                    compileChildExpressionToSql(expression, o.changeSeparator(null).changeGenerateQueryMapping(false).changeScalarContext(true)));
                o.build.prepareAppend(o.changeSeparator(null)).append(')');
            }
        }
    }
}
