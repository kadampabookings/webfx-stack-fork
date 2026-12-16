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
import dev.webfx.stack.orm.expression.terms.Dot;
import dev.webfx.stack.orm.expression.terms.ExpressionArray;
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
     * One cell's value, as it was before it became a string.
     *
     * <p><b>The kind is recorded here, where the value is still an object and the answer is a type
     * test.</b> None of it can be recovered from the text afterwards. {@code Organization 242} is a
     * perfectly ordinary thing for a text column to contain, so a reader that went looking for the
     * shape of an identity would be identifying a thing by what it resembles. A number is worse:
     * a postcode, a part number and a phone number all parse, and a column that calls them
     * quantities is a column that lies about them.
     *
     * <p>THIS REPLACED TWO PARALLEL MASKS, one per fact, which was the shape to stop at two. The
     * group arrived as a third fact and brought parts with it, which no flat mask can express --
     * and because the text is derived from the same place as the kind, the two can no longer
     * disagree about one cell.
     *
     * @param text  what to print where one string is all there is -- a printed grid, a delimited
     *              export, a tooltip
     * @param kind  what the value WAS
     * @param parts a group's members, each with its own kind, recursively; null for everything else
     */
    /**
     * @param path the dotted path from the row that produced this value — {@code country.name} for a
     *             member of {@code country.(name, east)} — or null where the caller had no expression
     *             to name it by. A caller holding pending edits looks them up by this: without it, a
     *             group cell can draw a member but cannot ask whether that member has been changed.
     */
    public record Value(String text, Kind kind, Value[] parts, String path) {

        /** What a cell held. */
        public enum Kind { IDENTITY, NUMBER, BOOLEAN, DATE, GROUP, OTHER }

        /** Between a group's members. The separator the explorer already puts between a field and
         *  what it reaches, so the grid and the graph punctuate alike. */
        public static final String JOIN = " · ";

        /** Whether this value is an identity -- {@code Organization 242} -- and not a value of its own. */
        public boolean isReference() {
            return kind == Kind.IDENTITY;
        }

        /** Whether this value was a number, and so is read from its last digit. */
        public boolean isNumber() {
            return kind == Kind.NUMBER;
        }

        /**
         * Whether this value was a yes or a no.
         *
         * <p>A caller that can only print keeps using {@link #text}, which is still "true" or
         * "false" -- the printed grid and the delimited export say what they always said. This is
         * for a caller that can draw: a column of the words true and false is read word by word,
         * where a column of boxes is read at a glance, and the thing being asked of it is usually
         * "which of these are set?" rather than "what does this one say?".
         *
         * <p>A null in a boolean column is NOT false and does not arrive here: it has no value to
         * take a kind from, so it stays OTHER and empty. Drawing it as an unticked box would state
         * something the row never said.
         */
        public boolean isDate() {
            return kind == Kind.DATE;
        }

        public boolean isBoolean() {
            return kind == Kind.BOOLEAN;
        }

        /**
         * What a cell held, kind and all.
         *
         * <p>A GROUP IS NOT A STRING, and until this read it the grid printed what Java prints for an
         * array it was never asked about -- {@code [Ljava.lang.Object;@38c58e45}, an address, in the
         * window AND in the CLI's printed table AND in the delimited export, because all three draw
         * the same cells.
         *
         * <p>An empty member is left out of the text rather than punctuated into it: a country with no
         * continent recorded reads {@code United Kingdom}, not {@code United Kingdom · }. The parts
         * keep the member, so anything that wants to know a member was absent still can.
         */
        static Value of(Object value) {
            return of(value, null, "");
        }

        /**
         * The same, naming each value by the path it came from.
         *
         * @param field  the select item this value was read for, or null when there is none
         * @param prefix what that expression hangs off, which is "" at the top of a row and
         *               {@code country} inside {@code country.(name, east)} — carried down so a
         *               member of a member still spells its whole path
         */
        static Value of(Object value, Expression<?> field, String prefix) {
            String path = pathOf(field, prefix);
            if (value == null)
                return new Value("", Kind.OTHER, null, path);
            if (value instanceof EntityId id)
                return new Value(name(id), Kind.IDENTITY, null, path);
            if (value instanceof Number)
                return new Value(String.valueOf(value), Kind.NUMBER, null, path);
            if (value instanceof Boolean)
                return new Value(String.valueOf(value), Kind.BOOLEAN, null, path);
            // BY THE VALUE'S OWN CLASS, like every line above it - and that was worth measuring rather
            // than assuming, because Entity.getLocalDateFieldValue runs what a row holds through
            // Times.toLocalDate, which reads as though a date column might arrive here as text. It does
            // not: the mapper converts to the field's declared type on the way in, so a result holding
            // the STRING "2026-12-25" for a date column gives an entity holding a LocalDate. Measured on
            // a fixture that stores it as text (DateCellCheck). An earlier version of this line asked the
            // field's declared type as well; removing it changed no check, which is the definition of a
            // guard that is not there. A value that somehow arrives unconverted falls back to the text
            // box, which takes the same ISO spelling anyway.
            if (value instanceof java.time.LocalDate)
                return new Value(String.valueOf(value), Kind.DATE, null, path);
            if (value instanceof Object[] array) {
                Expression<?>[] members = membersOf(field);
                String inside = groupPrefix(field, prefix);
                Value[] parts = new Value[array.length];
                StringBuilder joined = new StringBuilder();
                for (int i = 0; i < array.length; i++) {
                    parts[i] = of(array[i],
                                  members == null || i >= members.length ? null : members[i], inside);
                    if (parts[i].text().isEmpty())
                        continue;
                    if (joined.length() > 0)
                        joined.append(JOIN);
                    joined.append(parts[i].text());
                }
                return new Value(joined.toString(), Kind.GROUP, parts, path);
            }
            return new Value(String.valueOf(value), Kind.OTHER, null, path);
        }

        /** This value's whole path: what it is called, under whatever it hangs off. */
        private static String pathOf(Expression<?> field, String prefix) {
            if (field == null)
                return null;
            String own = String.valueOf(field);
            return prefix == null || prefix.isEmpty() ? own : prefix + "." + own;
        }

        /** The select items inside a group, or null where this item is not one. */
        private static Expression<?>[] membersOf(Expression<?> field) {
            if (field instanceof ExpressionArray<?> array)
                return array.getExpressions();
            if (field instanceof Dot<?> dot && dot.getRight() instanceof ExpressionArray<?> array)
                return array.getExpressions();
            return null;
        }

        /** What a group's members hang off: {@code country} for {@code country.(name, east)}. */
        private static String groupPrefix(Expression<?> field, String prefix) {
            String own = field instanceof Dot<?> dot ? String.valueOf(dot.getLeft()) : "";
            if (own.isEmpty())
                return prefix == null ? "" : prefix;
            return prefix == null || prefix.isEmpty() ? own : prefix + "." + own;
        }

        /** A value that is only text — what a caller with nothing but strings can say about a cell. */
        static Value text(String text) {
            return new Value(text == null ? "" : text, Kind.OTHER, null, null);
        }
    }

    /**
     * Headings and cells, or null when this statement is not one to read as entities.
     *
     * @param values one per cell, each knowing what it was -- see {@link Value}
     */
    public record Table(String[] headers, Value[][] values, EntityList<Entity> entities) {

        /**
         * The formatted table alone, for a caller with no use for the objects behind it.
         *
         * <p>The entities were always built -- the cells are drawn FROM them -- and until an explorer
         * wanted to walk them they were dropped on the way out, which made the mapping's work look like
         * string formatting. Carrying the list costs nothing: it is the same objects, already in a store.
         */
        public Table(String[] headers, String[][] cells) {
            this(headers, wrap(cells), null);
        }

        public Table(String[] headers, String[][] cells, EntityList<Entity> entities) {
            this(headers, wrap(cells), entities);
        }

        /** Strings alone, for a caller that has only strings: every cell an ordinary value. */
        private static Value[][] wrap(String[][] cells) {
            if (cells == null)
                return null;
            Value[][] values = new Value[cells.length][];
            for (int r = 0; r < cells.length; r++) {
                values[r] = new Value[cells[r].length];
                for (int c = 0; c < cells[r].length; c++)
                    values[r][c] = Value.text(cells[r][c]);
            }
            return values;
        }

        /**
         * The text of every cell, which is what a printed grid or a delimited export writes.
         *
         * <p>Derived rather than stored, so the text a cell shows and the kind it reports come from
         * one place and cannot drift apart.
         */
        public String[][] cells() {
            if (values == null)
                return new String[0][];
            String[][] cells = new String[values.length][];
            for (int r = 0; r < values.length; r++) {
                cells[r] = new String[values[r].length];
                for (int c = 0; c < values[r].length; c++)
                    cells[r][c] = values[r][c].text();
            }
            return cells;
        }

        /** Which cells hold an identity, for a caller that wants the whole mask. */
        public boolean[][] references() {
            if (values == null)
                return null;
            boolean[][] marks = new boolean[values.length][];
            for (int r = 0; r < values.length; r++) {
                marks[r] = new boolean[values[r].length];
                for (int c = 0; c < values[r].length; c++)
                    marks[r][c] = values[r][c].isReference();
            }
            return marks;
        }

        /** What that cell held, or null where nothing recorded it or the indices are out of range. */
        public Value value(int row, int column) {
            return values != null && row >= 0 && row < values.length
                   && column >= 0 && column < values[row].length ? values[row][column] : null;
        }

        /** Whether that cell holds an IDENTITY -- `Organization 242` -- and not a value of its own. */
        public boolean isReference(int row, int column) {
            Value value = value(row, column);
            return value != null && value.isReference();
        }

        /** Whether that cell held a NUMBER, and so is read from its last digit. */
        public boolean isNumber(int row, int column) {
            Value value = value(row, column);
            return value != null && value.isNumber();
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
            Value[][] values = new Value[entities.size()][fields.length];
            for (int r = 0; r < entities.size(); r++) {
                Entity entity = entities.get(r);
                for (int c = 0; c < fields.length; c++)
                    values[r][c] = Value.of(cellValue(entity, fields[c]), fields[c], "");
            }
            return new Table(headers, values, entities);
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
