package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.orm.datasourcemodel.service.DataSourceModelService;
import dev.webfx.stack.orm.domainmodel.DataSourceModel;
import dev.webfx.stack.orm.domainmodel.DomainClass;
import dev.webfx.stack.orm.domainmodel.DomainField;
import dev.webfx.stack.orm.domainmodel.DomainModel;
import dev.webfx.stack.orm.dql.sqlcompiler.mapping.QueryColumnToEntityFieldMapping;
import dev.webfx.stack.orm.dql.sqlcompiler.mapping.QueryRowToEntityMapping;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlCompiled;

/**
 * Headings for a result the server sends unnamed, worked out by compiling the statement here.
 *
 * <h3>What this replaces</h3>
 *
 * <p>A result over this path carries no column names at all — {@code getColumnNames()} is null — so a table
 * was headed {@code col0 col1 col2 col3}. Worse, Modality's DQL prepends each entity's id to the select
 * list, so a query for two fields comes back with four columns and the two nobody asked for are the
 * unlabelled ones. The honest reading of that table requires knowing a rule about the compiler.
 *
 * <p>The compiler is right here. This module's client already carries {@code webfx-stack-orm-dql} and the
 * domain model, which is what makes naming a matter of asking rather than guessing:
 * {@link QueryRowToEntityMapping#getPrimaryKeyColumnIndex()} IS the prepended id, and each
 * {@link QueryColumnToEntityFieldMapping} names the field its column holds — including, through
 * {@link QueryColumnToEntityFieldMapping#getForeignIdColumnMapping()}, the id column that travels beside a
 * foreign field.
 *
 * <h3>Why the count guard decides everything</h3>
 *
 * <p>This compilation is NOT the one that produced the result. The server compiled its own, from its own
 * snapshot, under the caller's read scope. Two compilers agreeing is the normal case and not a guarantee:
 * a client jar older than the server, a scope that rewrites more than a condition, a statement shape this
 * path does not model, and the headings would describe a result that is not there.
 *
 * <p>So the names are used only when the mapping accounts for EXACTLY the columns that came back. A
 * disagreement of one column is enough to fall back to positions, because the failure being avoided is not
 * an error message — it is a table where {@code name} sits above a column of country ids, which reads
 * perfectly and is wrong. {@code col0} is ugly and honest; a wrong heading is neither.
 *
 * @author Claude Code
 */
public final class DqlColumnNames {

    private DqlColumnNames() {
    }

    /**
     * Names for each column, or null when this cannot be established with certainty.
     *
     * <p>Null is the ordinary answer for anything unexpected — no model loaded in this process, a statement
     * that is not a select, a mapping that does not account for the columns — and the caller falls back to
     * positions. Nothing here throws: a heading is a convenience, and a convenience that can fail a run is
     * a poor trade.
     */
    public static String[] forStatement(Object dataSourceId, String statement, int columnCount) {
        try {
            if (statement == null || columnCount <= 0)
                return null;
            DataSourceModel dataSourceModel = DataSourceModelService.getDataSourceModel(dataSourceId);
            if (dataSourceModel == null)
                return null;
            SqlCompiled compiled = dataSourceModel.parseAndCompileSelect(statement);
            QueryRowToEntityMapping mapping = compiled == null ? null : compiled.getQueryMapping();
            if (mapping == null)
                return null;
            String[] names = new String[columnCount];
            DomainModel domainModel = dataSourceModel.getDomainModel();
            DomainClass rowClass = domainModel == null ? null : domainModel.getClass(mapping.getDomainClassId());
            if (!name(names, mapping.getPrimaryKeyColumnIndex(), "id"))
                return null;
            QueryColumnToEntityFieldMapping[] columns = mapping.getColumnMappings();
            if (columns != null)
                for (QueryColumnToEntityFieldMapping column : columns)
                    if (!nameColumn(names, column, rowClass, domainModel))
                        return null;
            // THE GUARD. Every column that came back must have been accounted for; one that was not means
            // this compilation and the server's do not describe the same result, and a heading from a
            // mapping that does not fit is worse than no heading at all.
            for (String name : names)
                if (name == null)
                    return null;
            return names;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Names one column and, where there is one, the foreign id column travelling beside it. */
    private static boolean nameColumn(String[] names, QueryColumnToEntityFieldMapping column,
                                      DomainClass rowClass, DomainModel domainModel) {
        QueryColumnToEntityFieldMapping idColumn = column.getForeignIdColumnMapping();
        if (idColumn == null)   // A field of the row's own class.
            return name(names, column.getColumnIndex(), fieldName(rowClass, column.getDomainFieldId()));
        // A field reached through a foreign key: 'country.name', with 'country.id' in the column the
        // mapping points at. Both are named from the same prefix, so the pair reads as the pair it is.
        String prefix = fieldName(rowClass, idColumn.getDomainFieldId());
        DomainClass foreignClass = domainModel == null ? null
                                                       : domainModel.getClass(idColumn.getForeignClassId());
        return name(names, idColumn.getColumnIndex(), prefix + ".id")
               && name(names, column.getColumnIndex(),
                       prefix + "." + fieldName(foreignClass, column.getDomainFieldId()));
    }

    /** The field's name in the model, or its id written out when the model cannot place it. */
    private static String fieldName(DomainClass owner, Object fieldId) {
        DomainField field = owner == null || fieldId == null ? null : owner.getFieldSilently(fieldId);
        return field != null ? field.getName() : String.valueOf(fieldId);
    }

    /**
     * Writes one name, refusing an index outside the result.
     *
     * <p>An out-of-range index is the loud half of the same disagreement the null sweep catches quietly:
     * the mapping is describing a wider result than the one in hand.
     */
    private static boolean name(String[] names, int columnIndex, String name) {
        if (columnIndex < 0 || columnIndex >= names.length)
            return false;
        names[columnIndex] = name;
        return true;
    }
}
