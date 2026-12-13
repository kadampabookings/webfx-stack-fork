package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.db.query.QueryResult;
import dev.webfx.stack.orm.datasourcemodel.service.DataSourceModelService;
import dev.webfx.stack.orm.domainmodel.DataSourceModel;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlCompiled;
import dev.webfx.stack.orm.entity.Entity;
import dev.webfx.stack.orm.entity.EntityId;
import dev.webfx.stack.orm.entity.EntityList;
import dev.webfx.stack.orm.entity.EntityStore;
import dev.webfx.stack.orm.domainmodel.DomainField;
import dev.webfx.stack.orm.entity.query_result_to_entities.QueryResultToEntitiesMapper;
import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.terms.Select;

/**
 * The table a Java or GWT client would draw: entities rebuilt in memory, then one expression evaluated per
 * cell.
 *
 * <h3>Why a second way of printing a result</h3>
 *
 * <p>The raw reading prints the result set as it arrived, which is honest and is not what was asked for.
 * {@code select name,country.name from Organization} arrives as four columns, because DQL prepends each
 * entity's id to the select list — so the operator reads a table whose shape they have to reconstruct from
 * a rule about the compiler.
 *
 * <p>Every UI client in this project solves that by not reading the result set at all. It rebuilds the
 * entities through the same query mapping, and then evaluates each select-clause expression against each
 * entity to fill a cell. The columns are then exactly the ones written down, in the order written, named
 * by the expressions themselves — ids appear when {@code id} was asked for and not otherwise.
 *
 * <p>This is that path, in a terminal. It is not a reimplementation: {@link QueryResultToEntitiesMapper}
 * and {@link Entity#evaluate(Expression)} are the client's own, so a cell here is the cell a grid would
 * show, including the values that come from expressions the database never computed.
 *
 * <h3>What it is not good for</h3>
 *
 * <p>An aggregate is not an entity. {@code select count(1) as n} maps to one entity whose id is a
 * degenerate constant, and evaluating {@code count(1)} against it asks a question only the database could
 * answer. Those statements belong in the raw reading, and the caller is expected to fall back to it —
 * which is why everything here answers null rather than throwing, as {@link DqlColumnNames} does.
 *
 * @author Claude Code
 */
public final class DqlEntityTable {

    private DqlEntityTable() {
    }

    /**
     * Headings and cells, or null when this statement is not one to read as entities.
     *
     * @param references which cells hold an identity rather than a value of the entity's own -- see
     *                   {@link #isReference}; null where nothing recorded it
     * @param numbers    which cells held a number -- see {@link #isNumber}; null where nothing
     *                   recorded it
     */
    public record Table(String[] headers, String[][] cells, boolean[][] references,
                        boolean[][] numbers, EntityList<Entity> entities) {

        /**
         * The formatted table alone, for a caller with no use for the objects behind it.
         *
         * <p>The entities were always built -- the cells are drawn FROM them -- and until an explorer
         * wanted to walk them they were dropped on the way out, which made the mapping's work look like
         * string formatting. Carrying the list costs nothing: it is the same objects, already in a store.
         */
        public Table(String[] headers, String[][] cells) {
            this(headers, cells, null, null, null);
        }

        public Table(String[] headers, String[][] cells, EntityList<Entity> entities) {
            this(headers, cells, null, null, entities);
        }

        /**
         * Whether that cell holds an IDENTITY -- `Organization 242` -- and not a value of its own.
         *
         * <p>RECORDED WHEN THE CELL IS BUILT, where the value is still an object and the answer is a
         * type test. It cannot be recovered from the string afterwards: `Organization 242` is a
         * perfectly ordinary thing for a text column to contain, and a reader that went looking for
         * the shape of one would be identifying a thing by what it resembles -- which is how a check
         * in this repository once started failing because a comment moved a line.
         */
        public boolean isReference(int row, int column) {
            return references != null && row >= 0 && row < references.length
                   && column >= 0 && column < references[row].length && references[row][column];
        }

        /**
         * Whether that cell held a NUMBER, recorded where the value still had a type.
         *
         * <p>Not recoverable from the string either, and the failure is worse than a mis-drawn cell:
         * a text column of postcodes, part numbers or phone numbers parses as numeric and would be
         * read back as arithmetic by whatever believed it. The question is what the value WAS.
         */
        public boolean isNumber(int row, int column) {
            return numbers != null && row >= 0 && row < numbers.length
                   && column >= 0 && column < numbers[row].length && numbers[row][column];
        }
    }

    /**
     * An identity as a person reads it: the class, then the key.
     *
     * <p>ONE RULE FOR BOTH RENDERINGS. The explorer named an object this way while the table beside it
     * printed {@code EntityId}'s own toString -- `ID[Organization:242]`, which is a debugger's
     * spelling of the same fact -- so the window said one thing in the graph and another in the grid
     * about the very same object. It leaked into the CLI's printed grid and its delimited export too.
     */
    public static String name(EntityId id) {
        return id.getDomainClass().getName() + " " + id.getPrimaryKey();
    }

    /**
     * The table, or null when it cannot be built with certainty.
     *
     * <p>Null covers everything unexpected: no model in this process, a statement that is not a select, a
     * mapping the compiler did not produce, an expression that cannot be evaluated against an entity. The
     * caller prints the raw reading instead, which always works.
     */
    /**
     * The same thing from the result a caller actually holds.
     *
     * <p>Added because unwrapping it at the call site made every caller name {@link QueryResult}, a type
     * they have no other use for — and a caller that names it needs to depend on the module it lives in.
     * That is a real cost rather than a tidiness point: the terminal compiled only because an unrelated
     * dependency happened to be present, and stopped the day it was removed.
     *
     * <p>A DIFFERENT NAME, not an overload. Two methods separated only by that parameter make javac load
     * {@link QueryResult} to choose between them, so an overload reintroduces the very dependency this
     * exists to remove — which it duly did, with the same error, before this was renamed.
     */
    public static Table from(Object dataSourceId, String statement, DqlResult result) {
        return from(dataSourceId, statement, result, DqlRunner.DEFAULT_HAS_DQL_RUNTIME);
    }

    /** The same, for a result fetched in a non-default DQL-runtime mode — see {@link #of}. */
    public static Table from(Object dataSourceId, String statement, DqlResult result,
                             boolean hasDqlRuntime) {
        return result == null ? null
            : of(dataSourceId, statement, result.queryResult(), hasDqlRuntime);
    }

    public static Table of(Object dataSourceId, String statement, QueryResult queryResult) {
        return of(dataSourceId, statement, queryResult, DqlRunner.DEFAULT_HAS_DQL_RUNTIME);
    }

    /**
     * The same, for rows fetched by a runner that told the server something other than the default.
     *
     * <p>{@code hasDqlRuntime} must be the value THAT RUN used — {@link DqlRunner#hasDqlRuntime()}, not
     * a flag that looks like it. It decides how this statement is compiled here, and the compilation
     * decides which column each field is read from; disagree with the server and the mapping lands on
     * the wrong columns without anything saying so.
     */
    public static Table of(Object dataSourceId, String statement, QueryResult queryResult,
                           boolean hasDqlRuntime) {
        try {
            if (statement == null || queryResult == null)
                return null;
            DataSourceModel dataSourceModel = DataSourceModelService.getDataSourceModel(dataSourceId);
            if (dataSourceModel == null)
                return null;
            Select<?> select = dataSourceModel.parseSelect(statement);
            if (select == null || select.getFields() == null)
                return null;
            Expression<?>[] fields = select.getFields().getExpressions();
            if (fields == null || fields.length == 0)
                return null;
            // COMPILED THE WAY THE SERVER COMPILED IT, or the mapping below is applied to columns that
            // were never sent. The rows arrive from a server told hasDqlRuntime=false, which compiles an
            // expression field INTO the SQL as one value; the one-argument compileSelect compiles with
            // compileExpressions=false, which asks instead for the persistent terms the expression is made
            // of. For `select id, siteOrd, site.id, site.ord from DocumentLine` that is 4 columns against
            // 5: the computed siteOrd was read as groupSite's foreign key, t1.site_id as groupSite.ord,
            // and a fifth column was asked for that did not exist, so the table drew blanks.
            SqlCompiled compiled = dataSourceModel.compileSelect(select, !hasDqlRuntime);
            if (compiled == null || compiled.getQueryMapping() == null)
                return null;
            EntityStore store = EntityStore.create(dataSourceModel);
            EntityList<Entity> entities = QueryResultToEntitiesMapper.mapQueryResultToEntities(
                queryResult, compiled.getQueryMapping(), store, "cli-table");
            if (entities == null)
                return null;
            String[] headers = new String[fields.length];
            for (int c = 0; c < fields.length; c++) {
                // An expression writes itself out as what was typed, aliases included: 'count(1) as n'
                // heads its own column. The fallback is plain defensiveness about a toString this code
                // does not own -- NOT a recorded failure. (I briefly believed it was one, having grepped
                // the output for headings I expected and concluded from their absence that there were
                // none. The separator was thirteen dashes under a thirteen-character heading, which is
                // what I should have read.)
                String header = String.valueOf(fields[c]);
                headers[c] = header == null || header.isBlank() ? "col" + c : header;
            }
            String[][] cells = new String[entities.size()][fields.length];
            boolean[][] references = new boolean[entities.size()][fields.length];
            boolean[][] numbers = new boolean[entities.size()][fields.length];
            for (int r = 0; r < entities.size(); r++) {
                Entity entity = entities.get(r);
                for (int c = 0; c < fields.length; c++) {
                    Object value = cellValue(entity, fields[c]);
                    references[r][c] = value instanceof EntityId;
                    numbers[r][c] = value instanceof Number;
                    cells[r][c] = value == null ? ""
                                : references[r][c] ? name((EntityId) value)
                                : String.valueOf(value);
                }
            }
            return new Table(headers, cells, references, numbers, entities);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * What to draw for one select item: the value the row carried, or the one the entity can work out.
     *
     * <p><b>Stored first, computed second, and that order is the point.</b> Evaluating alone was wrong in
     * exactly the case the server is doing the work: told the client has no DQL runtime, it compiles
     * {@code price_balance} into {@code t1.price_net-t1.price_deposit as price_balance} and sends the
     * ANSWER. The mapping puts that answer on the entity — {@code Document(pk: 164477, price_balance: 0)}
     * — but {@code evaluate} does not read it back, it recomputes from terminals that were never fetched,
     * and returns null. So a computed field drew blank whenever the server had already computed it, and
     * drew correctly only by accident, when the statement happened to select its terminals as well.
     * {@code select siteOrd from DocumentLine} was blank; {@code select siteOrd, site.ord ...} was not.
     *
     * <p>Evaluating is still needed and still second: told the client HAS a runtime, the server sends the
     * terminals instead and nothing is stored under the field, so the value exists only by being worked
     * out. Both were measured on the real compiler and mapper before this was written — 0 against null in
     * the compiled mode, 75 either way in the other — and DqlEntityTableCellCheck, over in
     * the KBS tool that owns the model these were measured against, holds them there.
     *
     * <p>A field loaded as a genuine null falls through to evaluate and comes back null, which is the
     * same answer by a longer road. Anything that is not a plain field — {@code count(1)}, {@code
     * site.ord} — was never stored under a field id and is evaluated as before.
     */
    private static Object cellValue(Entity entity, Expression<?> field) {
        if (entity == null)
            return null;
        if (field instanceof DomainField) {
            Object stored = entity.getFieldValue(((DomainField) field).getId());
            if (stored != null)
                return stored;
        }
        return entity.evaluate((Expression) field);
    }
}
