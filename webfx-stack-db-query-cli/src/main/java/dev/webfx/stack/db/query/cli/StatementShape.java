package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.orm.datasourcemodel.service.DataSourceModelService;
import dev.webfx.stack.orm.domainmodel.DataSourceModel;
import dev.webfx.stack.orm.domainmodel.DomainModel;
import dev.webfx.stack.orm.expression.Expression;
import dev.webfx.stack.orm.expression.terms.Delete;
import dev.webfx.stack.orm.expression.terms.DqlStatement;
import dev.webfx.stack.orm.expression.terms.Insert;
import dev.webfx.stack.orm.expression.terms.Update;

/**
 * Whether a statement READS or WRITES, and — when it writes — what it writes and where.
 *
 * <h3>A convenience, never an enforcement</h3>
 *
 * <p>Nothing here protects anything, and nothing here may be reported to the server as though it did. A
 * client that refuses to send a write stops nobody: an attacker holding a session speaks to the bus
 * directly and never runs this code. What this class decides is which of two <i>client</i> paths a typed
 * statement takes — {@code QueryService.executeQuery} or {@code SubmitService.executeSubmit} — and what to
 * put in front of the operator before the second of those is used. The server classifies the statement
 * again, on its own, from the statement itself; that judgement is the only one that counts, and this one
 * must never be sent along beside it as a claim that the work has already been done.
 *
 * <h3>Why the parser, and what the fallback is for</h3>
 *
 * <p>The verb is read from the SAME parse the server performs — {@code DomainModel.parseStatement}, which
 * answers a {@link dev.webfx.stack.orm.expression.terms.Select}, an {@link Insert}, an {@link Update} or a
 * {@link Delete}. That is also where the target entity, its alias, the set clause and the where come from,
 * already separated, so no part of this file guesses at DQL by looking for keywords in text.
 *
 * <p>The parse can fail — a statement half-typed, a model not loaded yet — and a tool that then said "this
 * is a read" would route a write down the read path on the strength of having understood nothing. So the
 * fallback reads the FIRST WORD only, and it is deliberately asymmetric: a write verb there makes this a
 * write, and only {@code select} or {@code with} makes it a read. Anything else is
 * {@link Verb#UNRECOGNISED}, which the window shows rather than resolves. The direction matters because
 * the two errors are not equal — calling a read a write costs a refusal the operator can read, and calling
 * a write a read sends it somewhere nobody was warned about.
 *
 * @author Claude Code
 */
public final class StatementShape {

    private StatementShape() {
    }

    /** What a statement does, as its first production says. */
    public enum Verb {
        SELECT, INSERT, UPDATE, DELETE,
        /** Neither — a statement being typed, or one this tool has no business guessing about. */
        UNRECOGNISED;

        /** Whether a statement with this verb changes rows. */
        public boolean writes() {
            return this == INSERT || this == UPDATE || this == DELETE;
        }
    }

    /**
     * One statement, taken apart.
     *
     * @param verb       what it does
     * @param entity     the domain class it writes, by name, or null when there is none to name
     * @param alias      the alias it gave that class, or null
     * @param setClause  {@code field=value, field=value} for an insert or update, or null
     * @param where      its where clause as DQL, or null when it carries none. <b>An update or delete with
     *                   a null where names no bound at all</b>, which is the shape the server refuses
     *                   outright; it is kept as null rather than as {@code "true"} so that nothing
     *                   downstream can mistake "everything" for a condition somebody wrote.
     * @param whereTree  the same where as the parsed expression, for the one caller that must ask it
     *                   questions text cannot answer — which {@code $n} it binds. Null whenever
     *                   {@code where} is
     * @param fromParser whether the parse answered, as opposed to the first-word fallback. False means
     *                   every field but {@code verb} is null, because a word is not a parse.
     */
    public record Shape(Verb verb, String entity, String alias, String setClause, String where,
                        Expression<?> whereTree, boolean fromParser) {

        /** Whether this statement changes rows. */
        public boolean writes() {
            return verb.writes();
        }

        /** The entity with its alias, as the statement wrote them — {@code Document d}, or {@code Document}. */
        public String target() {
            if (entity == null)
                return null;
            return alias == null ? entity : entity + " " + alias;
        }
    }

    /**
     * What this statement does, according to the compiler the server itself runs.
     *
     * <p>Quiet about a parse failure on purpose: a statement mid-typing is parsed on every keystroke in a
     * window that colours as you type, and an exception logged for each would bury the one that matters.
     * The fallback below says what little can be said without a parse, and says that it is little.
     */
    public static Shape of(Object dataSourceId, String dql) {
        String sent = DqlComments.blank(dql == null ? "" : dql);
        try {
            DataSourceModel model = DataSourceModelService.getDataSourceModel(dataSourceId);
            if (model != null) {
                DqlStatement<?> statement = model.parseStatement(sent);
                Shape parsed = shapeOf(statement);
                if (parsed != null)
                    return parsed;
            }
        } catch (Exception cannotParseYet) {
            // See the javadoc: the first word answers instead, and says it is only a word.
        }
        return new Shape(firstWordVerb(sent), null, null, null, null, null, false);
    }

    /**
     * What the parser says is wrong with this statement, or null when it has no complaint.
     *
     * <p>Asked at the moment of RUN, never while typing. {@link #of} parses on every keystroke and is
     * quiet about failing on purpose, because half a statement is unparseable by definition and a window
     * that said so would be shouting at somebody mid-sentence. The same failure at the moment of sending
     * is a different fact: the statement is finished, and the server it is going to will parse it,
     * refuse it, and WRITE THAT DOWN. On production those log lines land in the same place the read
     * census reads from, so a typo here is noise in a signal built to show real refusals.
     *
     * <h3>A question, never a refusal</h3>
     *
     * <p>What a caller does with this must be to ASK. This model and a deployed server's can legitimately
     * disagree - the window is built from today's source and production runs the last deploy, so a field
     * added since parses here and not there, and a field removed does the reverse. A tool that refused on
     * the strength of its own parse would one day refuse a statement that worked. The javadoc at the top
     * of this class says the same thing about the verb, and for the same reason.
     *
     * <h3>What it does not answer about</h3>
     *
     * <p>Null for text with no statement in it, because there is nothing to be wrong. Null, too, when no
     * model is loaded: not knowing is not the same as knowing it is wrong, and an operator told their
     * statement is broken by a tool that never looked at it learns to ignore the next warning as well.
     *
     * <p>A {@code call} and a transaction command are not DQL and the parser refuses both. Neither
     * reaches this, because the caller turns them back before the DQL path begins - which is the same
     * order {@code bind} already uses, for the same reason.
     */
    public static String parseRefusal(Object dataSourceId, String dql) {
        String sent = DqlComments.blank(dql == null ? "" : dql);
        if (sent.isBlank())
            return null;
        DataSourceModel model;
        try {
            model = DataSourceModelService.getDataSourceModel(dataSourceId);
        } catch (Exception noModelToAsk) {
            return null;
        }
        if (model == null)
            return null;
        try {
            model.parseStatement(sent);
            return null;
        } catch (Exception refused) {
            return reasonOf(refused);
        }
    }

    /**
     * What the parser actually complained about, unwrapped.
     *
     * <p>It throws a RuntimeException around an IllegalArgumentException, so the outer message is the
     * inner one with a class name in front of it. What an operator is shown is the sentence the parser
     * wrote - "Unable to resolve reference 'label' on class Event" - and not the plumbing it arrived in.
     */
    private static String reasonOf(Throwable thrown) {
        Throwable deepest = thrown;
        while (deepest.getCause() != null && deepest.getCause() != deepest)
            deepest = deepest.getCause();
        String said = deepest.getMessage();
        if (said == null || said.isBlank())
            said = deepest.getClass().getSimpleName();
        return said.strip();
    }

    /**
     * The shape of an already-parsed statement, or null when there is no statement.
     *
     * <p>Public because a caller that already holds a {@link DomainModel} — a check, a batch tool — should
     * not have to reach it through the data-source registry only to parse something it has parsed already.
     */
    public static Shape shapeOf(DqlStatement<?> statement) {
        if (statement == null)
            return null;
        if (statement instanceof Insert<?> insert)
            return new Shape(Verb.INSERT, nameOf(insert.getDomainClass()), insert.getDomainClassAlias(),
                             textOf(insert.getSetClause()), textOf(insert.getWhere()), insert.getWhere(),
                             true);
        if (statement instanceof Update<?> update)
            return new Shape(Verb.UPDATE, nameOf(update.getDomainClass()), update.getDomainClassAlias(),
                             textOf(update.getSetClause()), textOf(update.getWhere()), update.getWhere(),
                             true);
        if (statement instanceof Delete<?> delete)
            return new Shape(Verb.DELETE, nameOf(delete.getDomainClass()), delete.getDomainClassAlias(),
                             null, textOf(delete.getWhere()), delete.getWhere(), true);
        // Everything else the grammar can answer is a read: a select, a union of them, a with-query. They
        // are not taken apart here because nothing downstream asks anything about a read's shape.
        return new Shape(Verb.SELECT, null, null, null, null, null, true);
    }

    /**
     * The verb the first word names, for a statement the parser could not answer about.
     *
     * <p>Lower-cased and cut at the first character that cannot be part of a word, so {@code DELETE(} and
     * {@code delete\tDocument} both read as {@code delete}. A leading parenthesis belongs to a
     * parenthesised select and is skipped with the rest.
     */
    static Verb firstWordVerb(String dql) {   // package-private: the check asks for it directly
        if (dql == null)
            return Verb.UNRECOGNISED;
        int index = 0;
        while (index < dql.length() && (Character.isWhitespace(dql.charAt(index)) || dql.charAt(index) == '('))
            index++;
        int start = index;
        while (index < dql.length() && (Character.isLetter(dql.charAt(index))))
            index++;
        String word = dql.substring(start, index).toLowerCase();
        switch (word) {
            case "insert": return Verb.INSERT;
            case "update": return Verb.UPDATE;
            case "delete": return Verb.DELETE;
            // 'with' opens a CTE, which the grammar allows only in front of a select — see
            // ExpressionParser.cup's parser_start, where with_query is its own alternative beside the
            // three write statements. So it is a read, and saying so keeps an ordinary CTE query out of
            // the "this tool cannot tell" branch while it is being typed.
            case "select": case "with": return Verb.SELECT;
            default: return Verb.UNRECOGNISED;
        }
    }

    private static String nameOf(Object domainClass) {
        return domainClass == null ? null : domainClass.toString();
    }

    private static String textOf(Object expression) {
        return expression == null ? null : expression.toString();
    }
}
