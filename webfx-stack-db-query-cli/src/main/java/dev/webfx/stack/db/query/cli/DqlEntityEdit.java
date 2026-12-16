package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.db.submit.SubmitArgument;
import dev.webfx.stack.orm.entity.SubmitChangesResult;
import dev.webfx.stack.orm.datasourcemodel.service.DataSourceModelService;
import dev.webfx.stack.orm.domainmodel.DataSourceModel;
import dev.webfx.stack.orm.domainmodel.DomainClass;
import dev.webfx.stack.orm.domainmodel.DomainField;
import dev.webfx.stack.orm.entity.Entity;
import dev.webfx.stack.orm.entity.EntityId;
import dev.webfx.stack.orm.entity.EntityList;
import dev.webfx.stack.orm.entity.UpdateStore;
import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.terms.Dot;
import dev.webfx.stack.orm.expression.terms.Select;
import dev.webfx.extras.type.PrimType;
import dev.webfx.extras.type.Type;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Changes to an answer's objects, held until somebody says to send them.
 *
 * <p>An {@link UpdateStore} ABOVE the store the answer was mapped into, which is what makes a change
 * here reversible: the objects underneath are the answer as it was read, untouched, so cancelling is
 * dropping what is above them rather than re-reading anything.
 *
 * <p><b>Why it lives here and not in the window.</b> Same reason as {@link DqlEntityTree}: the caller
 * works in rows, columns, paths and strings, and never sees an entity, an expression or a store. The
 * window cannot be the thing that knows which fields the database will accept.
 *
 * @author Claude Code
 */
public final class DqlEntityEdit {

    /**
     * What became of one typed value.
     *
     * @param accepted whether the change was taken
     * @param text     how the stored value reads, for the caller to show in place of what was typed --
     *                 the point being that the window shows what was STORED and not what was keyed, so
     *                 the two cannot disagree on screen
     * @param problem  why it was refused, in words for a reader; null when accepted
     */
    public record Change(boolean accepted, String text, String problem) {}

    private final UpdateStore store;
    private final DqlEntityTable.Table table;
    private final Expression<?>[] columns;
    private final DomainClass rowClass;
    /**
     * What each written-to cell now reads, keyed by the ROW and the FIELD.
     *
     * <p><b>The TEXT and not merely the fact</b>, so that a view can draw a pending change without
     * anything underneath it being altered. The rows the answer was read into, and the nodes the graph
     * was built from, are left exactly as they came back; a view asks here first and falls back to what
     * it holds. That is what makes cancelling a single call rather than a restoration — there is
     * nothing to restore — and it is also what lets the grid and the graph show the same pending value
     * though neither was rebuilt.
     *
     * <p><b>Keyed by the OBJECT the change lands on and the field</b>, which is what an edit actually
     * is. Two earlier keys were wrong in two different ways, and each was found by asking a view to
     * show what another view had written:
     *
     * <ul>
     * <li>The grid's column and the graph's path — so the same field was {@code 0:1} to one and
     *     {@code 0:name} to the other, each view saw only its own changes, and one object appeared to
     *     hold two values.
     * <li>The row and the expression — better, but a row is where the reader was looking and not what
     *     they wrote to. Two organizations in one country, both showing {@code country.name}: editing
     *     each gives two entries and ONE update, so one of the two cells went on showing a value that
     *     was never stored, and the count claimed two changes where there was one field.
     * </ul>
     *
     * <p>Keyed by the target, both fall out: the two rows share a key because they share the object,
     * and a row whose link is EMPTY has no target at all — which is how the one remaining silent
     * no-op is caught. {@code Dot.setValue} does nothing when its left is null, so without this a
     * typed value would be accepted, washed, counted and never sent.
     */
    private final Map<String, Waiting> pending = new LinkedHashMap<>();

    /**
     * One change, kept whole so it can be made again.
     *
     * <p>The text is what the cell reads; the value is what the store was given. Both are held because
     * a change can be <b>taken back</b> — typed back to what the database holds — and the only way to
     * take one write out of an UpdateStore is to cancel the lot and make the others again. Keeping the
     * parsed value means replaying costs no re-parsing and cannot re-parse differently.
     */
    private record Waiting(int row, Expression<?> expression, Object value, String reads) {
    }

    /**
     * What cells read because they were written here AND SENT — kept apart from {@link #pending}.
     *
     * <p>Two states that look alike and are not. Both read differently from the answer; only one is
     * waiting. Held in one map they could not be told apart after a submit, and the next change would
     * light up every cell sent before it as though it were waiting too — a reader would be shown work
     * to approve that the server already has.
     *
     * <p>Cancelling drops {@link #pending} and leaves this alone, which is the same distinction said
     * backwards: what the server has taken is not this tool's to take back.
     */
    private final Map<String, String> sent = new LinkedHashMap<>();

    private DqlEntityEdit(UpdateStore store, DqlEntityTable.Table table, Expression<?>[] columns,
                          DomainClass rowClass) {
        this.store = store;
        this.table = table;
        this.columns = columns;
        this.rowClass = rowClass;
    }

    /** An editing session over that answer, or null when the answer is not one to edit. */
    public static DqlEntityEdit of(Object dataSourceId, String statement, DqlEntityTable.Table table) {
        try {
            if (table == null || table.entities() == null || table.entities().isEmpty())
                return null;
            DataSourceModel model = DataSourceModelService.getDataSourceModel(dataSourceId);
            if (model == null)
                return null;
            Select<?> select = model.parseSelect(statement);
            if (select == null || select.getFields() == null)
                return null;
            EntityList<Entity> entities = table.entities();
            // ABOVE the answer's own store, so the rows underneath stay as they were read.
            UpdateStore store = UpdateStore.createAbove(entities.get(0).getStore());
            // THE ROW'S CLASS FROM THE ROW, not from the select. A select names its class as whatever
            // the statement wrote, alias and all; the entities know what they are.
            return new DqlEntityEdit(store, table, select.getFields().getExpressions(),
                                     entities.get(0).getDomainClass());
        } catch (RuntimeException notEditable) {
            return null;
        }
    }

    // ── What can be written to ────────────────────────────────────────────────────────────────

    /** Whether that column of the grid writes to a field the database stores. */
    public boolean editable(int column) {
        return fieldOf(column) != null;
    }

    /** Whether that dotted path from a row writes to a field the database stores. */
    public boolean editable(String path) {
        return storedField(parse(path), rowClass) != null;
    }

    /**
     * Whether that path writes a field whose values are TEXT.
     *
     * <p>For a caller that renders a value and must decide whether to put quotes round it. The
     * question cannot be answered from the value: a field holding null previews as {@code null}
     * whatever its type, so a reader guessing from what is stored would leave the quotes off the
     * first thing ever typed into an empty text column.
     */
    public boolean textual(String path) {
        DomainField field = storedField(parse(path), rowClass);
        return field != null && field.getType() instanceof PrimType prim && prim == PrimType.STRING;
    }

    private DomainField fieldOf(int column) {
        return columns == null || column < 0 || column >= columns.length ? null
             : storedField(columns[column], rowClass);
    }

    private Expression<?> parse(String path) {
        try {
            return rowClass == null || path == null || path.isEmpty() ? null
                 : rowClass.getDomainModel().parseExpression(path, rowClass.getId());
        } catch (RuntimeException notAPath) {
            return null;
        }
    }

    /**
     * The field an expression WRITES TO, or null when it writes nowhere.
     *
     * <p><b>Asked explicitly, because writing nowhere is silent.</b> {@code Expression.setValue} has an
     * empty default body, so a column built on a function or a computed field accepts a write and
     * discards it — the window would show an edited cell, the preview would be empty, and nobody would
     * be told. The question has to be answered before the write, not by it.
     *
     * <p>Four refusals, and each is a different thing:
     * <ul>
     * <li><b>Not persistent</b> — {@code price_balance} is worked out, not stored.
     * <li><b>Backed by an expression</b> — the symbol reads from somewhere else, so setValue hands the
     *     write to that expression, which usually takes it nowhere.
     * <li><b>A foreign key</b> — the grid draws these as the objects they name, and typing a new key
     *     into one is re-pointing a link, which is a different act from correcting a value.
     * <li><b>The key itself</b> — refused BY NAME as well as by being computed. It happens to be a
     *     computed field in this model, so the first three rules already exclude it; a model where it
     *     was not would quietly make primary keys editable, and that is too large a thing to rest on
     *     an accident of how one model is written.
     * </ul>
     */
    private static DomainField storedField(Expression<?> expression, DomainClass owner) {
        if (expression == null || owner == null)
            return null;
        if (expression instanceof Dot dot) {
            // What the left leads to owns the right. A group's right side is an ExpressionArray, which
            // is not a field and falls out below.
            DomainClass far = leadsTo(dot.getLeft(), owner);
            return far == null ? null : storedField(dot.getRight(), far);
        }
        if (expression instanceof DomainField field)
            return field.isPersistent() && field.getExpression() == null
                   && field.getForeignClass() == null && !"id".equals(field.getName())
                 ? field : null;
        return null;
    }

    /**
     * The class a left-hand side leads to, or null when it leads nowhere.
     *
     * <p>Recursive because the graph is walked as far as somebody opens it: the grid asks about
     * {@code country.name}, but a reader three levels into the tree is looking at
     * {@code country.continent.name}, and a resolver that only understood one hop would have called
     * that one unwritable while drawing it as a field like any other.
     */
    private static DomainClass leadsTo(Expression<?> expression, DomainClass owner) {
        if (expression instanceof DomainField field)
            return field.getForeignClass();
        if (expression instanceof Dot dot) {
            DomainClass next = leadsTo(dot.getLeft(), owner);
            return next == null ? null : leadsTo(dot.getRight(), next);
        }
        return null;
    }

    // ── Writing ───────────────────────────────────────────────────────────────────────────────

    /** Writes a typed value into that cell of the grid. */
    public Change set(int row, int column, String typed) {
        Expression<?> expression = columnExpression(column);
        return write(row, expression, fieldOf(column), typed);
    }

    /** Writes a typed value into that dotted path from that row. */
    public Change set(int row, String path, String typed) {
        Expression<?> expression = parse(path);
        return write(row, expression, storedField(expression, rowClass), typed);
    }

    private Expression<?> columnExpression(int column) {
        return columns == null || column < 0 || column >= columns.length ? null : columns[column];
    }

    /**
     * Where a change to that field of that row is remembered — see {@link #pending}.
     *
     * <p>Null when there is nothing to write to: no stored field behind the expression, or a link that
     * leads nowhere from this row.
     */
    private String where(int row, Expression<?> expression) {
        DomainField field = storedField(expression, rowClass);
        Object owner = ownerId(row, expression);
        return field == null || owner == null ? null : owner + "·" + field.getName();
    }

    /**
     * The id of the entity the field lives ON: this row's own, or whatever its link leads to.
     *
     * <p>Read from the row as the answer holds it, not from the editable copy, so the same cell gives
     * the same key before and after it is written to.
     */
    private Object ownerId(int row, Expression<?> expression) {
        EntityList<Entity> entities = table.entities();
        if (expression == null || row < 0 || row >= entities.size())
            return null;
        Entity entity = entities.get(row);
        if (!(expression instanceof Dot dot))
            return entity.getId();
        try {
            // Null where the link is empty, which is the whole point of asking.
            return entity.evaluate((Expression) dot.getLeft());
        } catch (RuntimeException notLoaded) {
            return null;
        }
    }

    private Change write(int row, Expression<?> expression, DomainField field, String typed) {
        if (field == null || expression == null)
            return new Change(false, null, "this column is not a field the database stores");
        EntityList<Entity> entities = table.entities();
        if (row < 0 || row >= entities.size())
            return new Change(false, null, "no such row");
        String where = where(row, expression);
        if (where == null)
            // A LINK THAT LEADS NOWHERE. Refused before anything is written, because writing it would
            // be the silent no-op this class exists to prevent: Dot.setValue does nothing at all when
            // its left is null, and the cell would have been washed and counted for a change that was
            // never going anywhere.
            return new Change(false, null, expression instanceof Dot dot
                ? "this row has no " + dot.getLeft() + ", so there is nothing to write to"
                : "there is nothing here to write to");
        Object value;
        try {
            value = valueOf(typed, field.getType());
        } catch (RuntimeException wrongShape) {
            return new Change(false, null, wrongShape.getMessage());
        }
        // ALREADY WHAT IT HOLDS, so nothing is written and nothing is waiting. A cell opened and shut
        // with Enter is the commonest way to arrive here, and it is not an edit.
        if (unchanged(row, expression, value)) {
            if (pending.remove(where) != null)
                replay();          // it had been changed and has now been put back
            return new Change(true, textOf(value), null);
        }
        String refused = apply(row, expression, value);
        if (refused != null)
            return new Change(false, null, refused);
        String reads = textOf(value);
        pending.put(where, new Waiting(row, expression, value, reads));
        return new Change(true, reads, null);
    }

    /**
     * Writes it into the update store, opening what it lands on first — the part of {@link #write}
     * that touches the store, and the part a replay repeats.
     *
     * @return the reason it could not be written, or null when it was
     */
    private String apply(int row, Expression<?> expression, Object value) {
        EntityList<Entity> entities = table.entities();
        // THE COPY IN THE UPDATE STORE, never the entity the answer was read into. updateEntity hands
        // back one that records what is written to it; writing to the original would change what the
        // grid is comparing against and leave nothing to cancel back to.
        Entity editable = store.updateEntity(entities.get(row));
        if (editable == null)
            return "this row cannot be opened for writing";
        // AND THE OBJECT AT THE FAR END OF A LINK, OPENED FIRST. Dot.setValue asks the store it is
        // writing in to turn the key into an object, and that store is this one -- which holds only
        // what has been opened for writing. The country sits in the store underneath, so without this
        // the lookup gives null and the write throws inside the expression. It compiled and passed
        // every check that only asked whether country.name WAS writable; the first one that actually
        // wrote through a link found it.
        if (expression instanceof Dot dot && ownerId(row, expression) instanceof EntityId farId) {
            Entity far = entities.get(row).getStore().getEntity(farId);
            if (far == null)
                return "the " + dot.getLeft()
                       + " this row points at was not loaded, so it cannot be written to";
            store.updateEntity(far);
        }
        editable.setExpressionValue((Expression) expression, value);
        return null;
    }

    /**
     * Throws away every write and makes the ones still waiting again.
     *
     * <p><b>Because an UpdateStore has no way to take ONE write back.</b> It records that a field was
     * set; setting it again to the value the database already holds is still a change, and would still
     * come out as a statement. So a cell typed back to what it was is removed from {@link #pending}
     * and the rest are replayed onto an empty store — which is the only arrangement where the preview
     * can be trusted to show what is actually waiting.
     */
    private void replay() {
        store.cancelChanges();
        for (Waiting again : pending.values())
            apply(again.row(), again.expression(), again.value());
    }

    /** What a value reads as in a cell. Empty for null, because an empty cell IS null here. */
    private static String textOf(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /**
     * Whether that is already what the row holds — in which case it is not an edit at all.
     *
     * <p>Opening a cell and pressing Enter sends the value straight back, and without this the window
     * washed it amber, counted it and offered to send a statement setting a column to what it already
     * contained. Compared on the PARSED value and on the text, since a field whose type round-trips
     * through two Java types (an Integer column read as a Long) would otherwise differ as objects
     * while being the same number.
     *
     * <p>Read from the answer's own entity, never the editable copy, so this asks what the DATABASE
     * holds rather than what has been typed since.
     */
    private boolean unchanged(int row, Expression<?> expression, Object value) {
        Object held;
        try {
            held = table.entities().get(row).evaluate((Expression) expression);
        } catch (RuntimeException cannotRead) {
            // Not comparable is not the same as equal: treat it as a change and let the write decide.
            return false;
        }
        return java.util.Objects.equals(value, held) || textOf(value).equals(textOf(held));
    }

    /**
     * The typed value a field of that type will take, or an exception saying why not.
     *
     * <p>Empty clears the field rather than storing an empty string: a reader who deletes what is in a
     * cell means the cell to be empty, and in a database that is null.
     */
    private static Object valueOf(String typed, Type type) {
        String text = typed == null ? "" : typed.trim();
        if (text.isEmpty())
            return null;
        if (!(type instanceof PrimType prim))
            throw new IllegalArgumentException("this tool cannot type a " + type + " value");
        switch (prim) {
            case STRING: return text;
            case BOOLEAN:
                if ("true".equalsIgnoreCase(text)) return Boolean.TRUE;
                if ("false".equalsIgnoreCase(text)) return Boolean.FALSE;
                throw new IllegalArgumentException("a boolean is true or false, not " + quoted(text));
            case BYTE: case SHORT: case INTEGER:
                return asInteger(text);
            case LONG:
                try { return Long.parseLong(text); }
                catch (NumberFormatException e) { throw whole(text); }
            case FLOAT: case DOUBLE:
                try { return Double.parseDouble(text); }
                catch (NumberFormatException e) {
                    throw new IllegalArgumentException(quoted(text) + " is not a number");
                }
            // DATES AND TIMES THAT CARRY NO ZONE, read as ISO-8601 and nothing else. These were refused
            // along with INSTANT until December 2026, on the grounds that typing one means deciding a
            // format and a zone and that guessing either is how a date lands a day out without anybody
            // seeing. That is true of an instant and of nothing else here: a LOCAL_DATE is a date on a
            // calendar with no zone to guess, and java.time's own parser takes the one spelling and
            // throws on everything else, so there is no format to decide either. The grid already draws
            // them this way, so what is typed is what was read.
            case LOCAL_DATE:
                return parsed(text, "a date", "2026-12-25", LocalDate::parse);
            case LOCAL_TIME:
                return parsed(text, "a time", "14:30", LocalTime::parse);
            case LOCAL_DATE_TIME:
                // A space where ISO puts a T. Two spellings, both unambiguous, and the second is the one
                // people type - admitting it is not the guessing the paragraph above refuses, which is
                // about deciding BETWEEN readings of the same text.
                return parsed(text.replace(' ', 'T'), "a date and a time", "2026-12-25T14:30", LocalDateTime::parse);
            case YEAR_MONTH:
                return parsed(text, "a month", "2026-12", YearMonth::parse);
            case INSTANT:
                // The one that genuinely cannot be typed. An instant is a moment on the timeline, so a
                // date and a time do not name one until a zone says which midnight was meant - and a
                // tool that picked a zone here would be writing a value an hour or a day from what the
                // reader meant, with nothing on screen to show it had chosen.
                throw new IllegalArgumentException(
                    "an instant is a moment on the timeline, not a reading on a calendar: naming one"
                    + " needs a time zone, which this tool will not choose for you");
            default:
                throw new IllegalArgumentException("this tool cannot type a " + prim + " value");
        }
    }

    /**
     * {@code text} read by {@code parser}, or a refusal that shows the shape it wanted.
     *
     * <p>The example is in the message because "is not a date" leaves a reader guessing which of the
     * several ways they might write one this tool takes, and the answer - ISO-8601 - is not the one a
     * British reader writes by hand.
     */
    private static Object parsed(String text, String what, String example,
                                 java.util.function.Function<String, Object> parser) {
        try {
            return parser.apply(text);
        } catch (DateTimeException notThatShape) {
            throw new IllegalArgumentException(
                quoted(text) + " is not " + what + " this can read: write it as " + example);
        }
    }

    private static Object asInteger(String text) {
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            throw whole(text);
        }
    }

    private static IllegalArgumentException whole(String text) {
        return new IllegalArgumentException(quoted(text) + " is not a whole number");
    }

    private static String quoted(String text) {
        return "\"" + text + "\"";
    }

    // ── What is pending, and what to do with it ───────────────────────────────────────────────

    /** Whether anything is waiting to be sent. */
    public boolean hasChanges() {
        return store.hasChanges();
    }

    /** What that cell of the grid now reads, or null where nobody has written to it. */
    public String changedText(int row, int column) {
        return reads(where(row, columnExpression(column)));
    }

    /** What that path from that row now reads, or null where nobody has written to it. */
    public String changedText(int row, String path) {
        return reads(where(row, parse(path)));
    }

    private String reads(String where) {
        if (where == null)
            return null;
        Waiting waiting = pending.get(where);
        return waiting != null ? waiting.reads() : sent.get(where);
    }

    /** Whether that cell of the grid is waiting to be sent. */
    public boolean waiting(int row, int column) {
        return pending.containsKey(where(row, columnExpression(column)));
    }

    /** Whether that path from that row is waiting to be sent. */
    public boolean waiting(int row, String path) {
        return pending.containsKey(where(row, parse(path)));
    }

    /** How many cells are waiting, for a caller that has to put it in words. */
    public int waitingCount() {
        return pending.size();
    }

    /** Drops everything pending. The objects underneath were never touched, so the answer stands. */
    public void cancel() {
        store.cancelChanges();
        pending.clear();
    }

    /**
     * The statements a submit would send, in the order it would send them.
     *
     * <p>From {@link UpdateStore#generateSubmitBatch}, which is the call the submit itself makes, so
     * what is shown and what goes cannot be two different things.
     */
    public List<String> preview() {
        List<String> lines = new ArrayList<>();
        for (SubmitArgument argument : store.generateSubmitBatch().getArray())
            lines.add(render(argument));
        return lines;
    }

    private static String render(SubmitArgument argument) {
        StringBuilder say = new StringBuilder(argument.getStatement());
        Object[] parameters = argument.getParameters();
        // ONE STATEMENT, SEVERAL ROWS. The generator groups changes that come out as the same
        // statement -- the same field of two objects of one class -- and hands it ONE parameter: a
        // batch holding a set per row. Numbering that $1 was a plain lie on the one screen where
        // being exact matters: it named a single value where there were four, and the $n stopped
        // lining up with the ?s the reader was counting against. Printed a row to a line instead.
        if (parameters != null && parameters.length == 1
            && parameters[0] instanceof dev.webfx.platform.async.Batch<?> batch) {
            Object[] rows = batch.getArray();
            say.append("\n    ").append(rows.length)
               .append(rows.length == 1 ? " row:" : " rows, one per line:");
            for (Object row : rows)
                say.append("\n      ").append(values(row));
            return say.toString();
        }
        if (parameters != null && parameters.length > 0) {
            say.append("\n    ");
            for (int i = 0; i < parameters.length; i++) {
                if (i > 0)
                    say.append(", ");
                // NUMBERED AS THE STATEMENT NUMBERS THEM, because a reader checking a preview against a
                // statement full of ? is matching positions, and a bare list makes them count.
                say.append('$').append(i + 1).append('=')
                   .append(parameters[i] == null ? "null" : String.valueOf(parameters[i]));
            }
        }
        return say.toString();
    }

    /** One row of a batch, as the values it binds in the order the statement takes them. */
    private static String values(Object row) {
        if (!(row instanceof Object[] set))
            return String.valueOf(row);
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < set.length; i++)
            line.append(i > 0 ? ", " : "").append(set[i] == null ? "null" : String.valueOf(set[i]));
        return line.toString();
    }

    /**
     * Sends them, as whoever is connected, AND WAITS — throwing if the server refuses.
     *
     * <p><b>It blocks, and that is the requirement rather than a simplification.</b> In this tool a
     * caller's connection and restored session are open only for as long as a call is on the stack:
     * the window opens one, does the work, and closes it. A submit that returned immediately and
     * landed later would land after that connection had gone, with no session restored — so it would
     * go as nobody, or as whoever was restored next. A tool whose whole purpose is to say which caller
     * did what cannot have a write that chooses its own caller by timing.
     *
     * <p>Blocking also keeps webfx async out of the caller, which in a modular build is a module the
     * view would otherwise have to be allowed to read.
     *
     * <p>On success what was waiting becomes what the row READS: still different from the answer the
     * caller was handed, no longer anything anybody has to approve. A refusal moves nothing and throws,
     * so the changes stay waiting and can be corrected and sent again rather than typed afresh.
     *
     * @param timeoutMillis how long to wait before giving up on an answer
     * @return how many rows the server says it changed
     */
    public int submitAndWait(long timeoutMillis) {
        SubmitChangesResult result = dev.webfx.stack.db.query.cli.ClientRuntime.await(
            // THE SUBJECT OF await's OWN SENTENCE, which reads "<what> was refused: ...". "The changes"
            // made that "The changes was refused" -- on the one line somebody reads when a write did
            // not happen, and the first thing the window's author noticed in a screenshot of it.
            store.submitChanges(), timeoutMillis, "This write");
        // WHAT THEY READ, not how they got there: once sent, a cell is simply showing a value the
        // database now holds, and nothing about it is waiting any more.
        for (Map.Entry<String, Waiting> gone : pending.entrySet())
            sent.put(gone.getKey(), gone.getValue().reads());
        pending.clear();
        return result == null ? 0 : result.getRowCount();
    }
}
