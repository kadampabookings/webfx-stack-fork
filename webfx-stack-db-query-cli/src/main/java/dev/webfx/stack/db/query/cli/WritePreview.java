package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.orm.expression.CollectOptions;
import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.terms.ParameterReference;

import java.util.ArrayList;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The rows an update or a delete would change, asked for BEFORE it is sent — and the same statement bound
 * to exactly those rows.
 *
 * <h3>What this is for, and what it is not</h3>
 *
 * <p>Two different things, and they are easy to confuse. The first is for the OPERATOR: a count and a list
 * of ids, shown before anything is committed, so that "this touches one row" and "this touches eleven
 * thousand" are told apart while there is still time. The second is for the STATEMENT: a where resolved
 * into {@code where id in (…)} names the rows that were on screen and no others, so what was approved is
 * what runs — a range, a subquery or a disjunction re-evaluated at commit time can match a row that was
 * not in the list when it was read.
 *
 * <p>It is a client-side convenience in both halves. The server judges the statement it receives, from
 * the statement, exactly as it judges any other; nothing here is reported to it, and a bounded rewrite is
 * offered because it is a narrower statement, not because this tool has pronounced it safe.
 *
 * <h3>Why the probe is the where and nothing else</h3>
 *
 * <p>{@code select id from <target> where <where>} is built from the PARSED where rather than from the
 * statement's text, so what is counted is what the server will match — not what a text splitter thought
 * the word "where" introduced. The alias is carried over because the where may use it.
 *
 * <h3>The parameter rule, which is a real restriction and is said out loud</h3>
 *
 * <p>Named parameters ({@code :name}) are free: a statement's names are looked up by name when it is
 * bound, so the probe may be given all of them and use the ones it needs.
 *
 * <p>Positional {@code $n} are not, because {@code $n} is an index into the caller's array and the array
 * has to arrive whole up to the highest index used. A where that binds {@code $2} while the set clause
 * binds {@code $1} compiles to SQL referring to {@code $2} with two values supplied and nothing for
 * {@code $1} — which the database refuses, for the good reason that it cannot know what type the gap is.
 * So the probe is offered when the where's indexes are {@code $1..$k} with no gap, and refused with that
 * sentence otherwise. The way out is to number the where's values first, which costs the operator one
 * edit; the alternative — renumbering their statement for them — would mean sending something other than
 * what they wrote.
 *
 * @author Claude Code
 */
public final class WritePreview {

    private WritePreview() {
    }

    /**
     * How many ids a bounded rewrite will carry before this stops being a sensible thing to send.
     *
     * <p>Not a safety limit: a statement that would change 40,000 rows is refused by nothing here, and may
     * still be sent as the operator wrote it. It is a limit on the REWRITE, because forty thousand ids in
     * one {@code in} list is a statement nobody can read, a log line nobody can read, and a query plan
     * worse than the condition it replaced. Above it the preview still reports the count, which is the
     * part that was worth having.
     */
    public static final int MOST_IDS_WORTH_LISTING = 1000;

    /**
     * The read that answers "which rows would this change", or why it cannot be built.
     *
     * @param statement  {@code select id from <target> where <where>}, or null when {@code refusal} is set
     * @param parameters the values it must be run with — the caller's first {@code k}, where {@code k} is
     *                   the highest {@code $n} the where uses
     * @param names      the caller's parameter names, passed through unchanged, or null
     * @param refusal    why there is no probe, in a sentence for the operator, or null when there is one
     */
    public record Probe(String statement, Object[] parameters, String[] names, String refusal) {

        /** Whether this probe can be run. */
        public boolean isRunnable() {
            return refusal == null;
        }
    }

    /**
     * The read that would list the rows this write changes.
     *
     * @param parameters the values bound to the whole statement, as the operator supplied them
     * @param names      their names when the statement used {@code :name}, or null
     */
    public static Probe probeFor(StatementShape.Shape shape, Object[] parameters, String[] names) {
        if (shape == null || !shape.writes())
            return new Probe(null, null, null,
                "Only an update or a delete changes rows that already exist, so only those can be listed"
                + " before they change.");
        if (shape.verb() == StatementShape.Verb.INSERT)
            return new Probe(null, null, null,
                "An insert creates rows rather than changing ones that are there, so there is nothing to"
                + " list beforehand. The row it creates comes back as its generated key.");
        if (!shape.fromParser() || shape.entity() == null)
            return new Probe(null, null, null,
                "This statement has not been parsed, so the rows it would change cannot be worked out."
                + " The server is still the judge of whether it is valid — this tool simply cannot show"
                + " you the rows first.");
        if (shape.where() == null)
            return new Probe(null, null, null,
                "This " + shape.verb().name().toLowerCase() + " names no rows at all: with no where"
                + " clause it is every row in " + shape.entity() + ". There is nothing to list that is"
                + " narrower than the table.");
        SortedSet<Integer> indexes = positionalIndexesIn(shape.whereTree());
        int highest = indexes.isEmpty() ? 0 : indexes.last();
        if (indexes.size() != highest)
            return new Probe(null, null, null,
                "The rows cannot be listed first, because this where binds " + spell(indexes) + " while"
                + " the values ahead of them are bound somewhere else in the statement. A positional"
                + " value is an index into one array, and the array has to arrive whole: number the"
                + " where's values $1 upwards, or write them into the statement, and the rows can be"
                + " shown.");
        int namedCount = names == null ? 0 : names.length;
        int suppliedPositional = (parameters == null ? 0 : parameters.length) - namedCount;
        if (highest > suppliedPositional)
            return new Probe(null, null, null,
                "The where binds $" + highest + " and only " + suppliedPositional + " positional value"
                + (suppliedPositional == 1 ? " was" : "s were") + " supplied, so the rows cannot be"
                + " listed first.");
        // The caller's own positional block, cut to what the probe uses, with every NAMED value kept
        // after it. The named ones are safe to carry whole: a statement's names are matched by name when
        // it is bound, and a name it does not use is dropped rather than bound to the wrong slot.
        Object[] probeParameters = new Object[highest + namedCount];
        for (int i = 0; i < highest; i++)
            probeParameters[i] = parameters[i];
        for (int i = 0; i < namedCount; i++)
            probeParameters[highest + i] = parameters[(parameters.length - namedCount) + i];
        return new Probe("select id from " + shape.target() + " where " + shape.where(),
                         probeParameters, names, null);
    }

    /**
     * Whether the write can be re-aimed at the rows that were listed — or why it cannot.
     *
     * <h3>The rewrite can create the very gap the probe refuses</h3>
     *
     * <p>A runnable probe guarantees the where binds {@code $1..$k} with nothing missing. It does NOT
     * guarantee that those are the statement's only values: {@code update Document set confirmed=$2
     * where ref>$1} has a gapless where and a set clause binding {@code $2}. Replace that where by an id
     * list and what is left references {@code $2} alone — and the array still has to arrive whole up to
     * index 2, so {@code $1} is supplied and used by nothing. Postgres cannot type a parameter nothing
     * refers to, and the write fails with a message about {@code $1} that names neither the rewrite nor
     * the clause it came from.
     *
     * <p>Renumbering the set clause would mean editing DQL as text, which is the thing this class is
     * written to avoid: {@code set note='costs $2'} is not a parameter and no scanner can tell. So the
     * rewrite is offered only when the where accounts for EVERY value the statement binds, and otherwise
     * the operator is told to write those values in.
     *
     * @return null when the rewrite is safe to offer, or the sentence saying why it is not
     */
    public static String rewriteRefusal(StatementShape.Shape shape, Object[] parameters, String[] names) {
        if (shape == null || !shape.writes() || shape.whereTree() == null)
            return "There is no where clause to replace, so there is nothing to re-aim.";
        int namedCount = names == null ? 0 : names.length;
        int suppliedPositional = (parameters == null ? 0 : parameters.length) - namedCount;
        int inTheWhere = positionalIndexesIn(shape.whereTree()).size();
        if (suppliedPositional <= inTheWhere)
            return null;
        return "The rows can be listed, but the write cannot be re-aimed at them: it binds "
               + suppliedPositional + " value" + (suppliedPositional == 1 ? "" : "s") + " and only "
               + inTheWhere + " of them " + (inTheWhere == 1 ? "is" : "are") + " in its where, so the"
               + " rest are in its set clause. Renumbering those is string surgery this tool does not"
               + " do — write them into the statement, and it can be sent bound to exactly these rows.";
    }

    /**
     * The same write, bound to the rows that were listed.
     *
     * <p>{@code id in (…)} rather than the operator's condition, so that the statement sent names the rows
     * that were read and shown and no others. A condition is re-evaluated when it runs: between the
     * preview and the commit, a row can start matching a range or a subquery that it did not match when
     * the list was drawn, and that row would then be changed without ever having been on screen.
     *
     * <p>The ids are written in as plain values rather than bound, because they are ids this tool has just
     * read back from the server as numbers — not text anyone typed. Each is checked for being a number
     * all the same: this builds a statement by concatenation, and the one rule such a place has is that
     * nothing reaches it that was not proved to be a number first.
     *
     * @return the bounded statement, or null when it would be unreasonable to build one — no rows at all,
     *         or more ids than {@link #MOST_IDS_WORTH_LISTING}
     */
    public static String boundTo(StatementShape.Shape shape, List<String> ids) {
        if (shape == null || !shape.writes() || shape.verb() == StatementShape.Verb.INSERT
            || shape.entity() == null || ids == null || ids.isEmpty()
            || ids.size() > MOST_IDS_WORTH_LISTING)
            return null;
        StringBuilder list = new StringBuilder();
        for (String id : ids) {
            if (id == null || !isWholeNumber(id))
                throw new IllegalArgumentException(
                    "A row id came back as '" + id + "', which is not a number. A bounded statement is"
                    + " built by writing these ids into it, so one that is not a number is refused here"
                    + " rather than written in.");
            list.append(list.isEmpty() ? "" : ", ").append(id);
        }
        String bound = " where id in (" + list + ")";
        return shape.verb() == StatementShape.Verb.DELETE
            ? "delete " + shape.target() + bound
            : "update " + shape.target() + " set " + shape.setClause() + bound;
    }

    /**
     * The {@code $n} this where binds, in order.
     *
     * <p>Collected from the expression rather than scanned out of its text, and the difference is not
     * pedantic: {@code where name = 'invoice $2'} carries a {@code $2} that no scanner distinguishes from
     * a parameter, and a probe built on that reading asks for a value nobody is binding. A subquery's
     * parameters count as the where's, since the probe carries the subquery with it.
     */
    static SortedSet<Integer> positionalIndexesIn(Expression<?> where) {   // package-private: checked
        SortedSet<Integer> indexes = new TreeSet<>();
        if (where == null)
            return indexes;
        CollectOptions options = new CollectOptions(new ArrayList<>())
            .setIncludeParameter(true)
            .setTraverseSelect(true);
        where.collect(options);
        for (Expression<?> term : options.<Object>getCollectedTerms())
            if (term instanceof ParameterReference<?> parameter && parameter.getIndex() >= 1)
                indexes.add(parameter.getIndex());
        return indexes;
    }

    /** {@code $2}, or {@code $2 and $4}, or {@code $2, $4 and $5} — for a sentence, not for a statement. */
    private static String spell(SortedSet<Integer> indexes) {
        List<String> written = new ArrayList<>();
        for (Integer index : indexes)
            written.add("$" + index);
        if (written.size() == 1)
            return written.get(0);
        return String.join(", ", written.subList(0, written.size() - 1))
               + " and " + written.get(written.size() - 1);
    }

    private static boolean isWholeNumber(String value) {
        if (value.isEmpty() || value.length() > 19)
            return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            // ASCII '0'..'9' SPELLED OUT, not Character.isDigit, which answers true for the Devanagari
            // and Arabic-Indic digits as well. Those would be written into a statement by the caller
            // below and would reach the server as something it cannot parse -- a loud failure rather
            // than an injection, but the one place this code concatenates is the wrong place to be
            // approximately right.
            if (c < '0' || c > '9')
                return false;
        }
        return true;
    }
}
