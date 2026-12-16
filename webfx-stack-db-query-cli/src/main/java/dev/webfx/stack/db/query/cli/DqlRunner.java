package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.db.query.QueryArgument;
import dev.webfx.stack.db.query.QueryArgumentBuilder;
import dev.webfx.stack.db.query.QueryResult;
import dev.webfx.stack.db.query.QueryService;

/**
 * Runs a DQL statement as this caller, through the same service call a browser app makes.
 *
 * <h3>Counts, and why they are not capped</h3>
 *
 * <p>A count is {@code select count(1) as n from ...} — ordinary DQL, answered by the server, and so never
 * bounded by how many rows the tool was willing to carry. That is what lets every invariant be a comparison
 * of counts: {@code scoped(E) <= unscoped(E)} says nothing if either side might have been truncated on the
 * way out.
 *
 * <h3>Rows, and why the limit is the server's</h3>
 *
 * <p>{@code limit} and {@code offset} are in the DQL grammar, so a row probe is paged by appending them to
 * the statement and letting the server do the work. The alternative — fetching everything and printing the
 * first hundred — would move the caller's rows into this process before deciding not to look at them, which
 * is the opposite of what an instrument about read scope should do.
 *
 * <p>Appending is refused when the statement already ends in a {@code limit} or {@code offset} of its own,
 * because two limits is a statement nobody wrote and the quieter outcome — silently honouring one of them —
 * would make a paged result look complete.
 *
 * @author Claude Code
 */
public final class DqlRunner {

    /** The language every client statement must declare; a null language is refused by the server as raw SQL. */
    public static final String DQL = "DQL";

    /**
     * What this tool says about itself when nobody chooses: that it has no DQL runtime, so the server
     * compiles an expression field into the SQL instead of sending back the terminals it is made of.
     *
     * <p>FALSE is the honest default. Reading a result's values is not evaluating DQL, and a tool that
     * claimed a runtime it lacks would be sent terminals it cannot assemble.
     *
     * <p><b>Whoever changes it owns an agreement.</b> {@link DqlEntityTable} rebuilds entities from a
     * compilation of the same statement, and a compilation that disagrees about this flag produces a
     * different number of columns in a different order. The mapping is then applied to the wrong columns
     * and the table draws wrong values — silently, because nothing about the rows says which compilation
     * they came from. That is not hypothetical: it drew blanks for every expression field reaching
     * through a foreign key until 2026-12-11, and was invisible only because such fields compiled to SQL
     * Postgres refused outright, so the query died before the mapping was reached.
     *
     * <p>While this was a constant the agreement was free. It is a per-run choice now, so it is not:
     * a runner built with one value and a table built with the other is the same bug, re-armed. Pass
     * {@link #hasDqlRuntime()} to {@link DqlEntityTable#of(Object, String, QueryResult, boolean)} rather
     * than passing a flag of your own that happens to look the same.
     */
    public static final boolean DEFAULT_HAS_DQL_RUNTIME = false;

    private final Object dataSourceId;
    private final long timeoutMillis;
    private final boolean hasDqlRuntime;

    public DqlRunner(Object dataSourceId, long timeoutMillis) {
        this(dataSourceId, timeoutMillis, DEFAULT_HAS_DQL_RUNTIME);
    }

    /**
     * A runner that tells the server something other than the default about its DQL runtime.
     *
     * <p>For asking the same statement both ways and comparing what comes back, which is the only
     * reason to want this. Read {@link #DEFAULT_HAS_DQL_RUNTIME} before using it: the value chosen here
     * has to reach the table as well.
     */
    public DqlRunner(Object dataSourceId, long timeoutMillis, boolean hasDqlRuntime) {
        this.dataSourceId = dataSourceId;
        this.timeoutMillis = timeoutMillis;
        this.hasDqlRuntime = hasDqlRuntime;
    }

    /** What this runner told the server, and therefore what a table built from its rows must assume. */
    public boolean hasDqlRuntime() {
        return hasDqlRuntime;
    }

    /**
     * Builds the argument a probe is sent as.
     *
     * <p>{@code hasDqlRuntime} is false because this tool has no DQL runtime: it reads a result's values, it
     * does not evaluate expression terminals. That is the same thing the React clients say, and it tells the
     * server to compile expression fields to SQL rather than sending terminals back.
     *
     * <p><b>Parameter names were once never set at all</b>, and the narrower rule that replaced it is worth
     * stating because the old one was simpler. DQL has two parameter syntaxes and the window lets an
     * operator type either, so a {@code ?event} statement has to be bindable or it cannot be run at all.
     * What must not happen is a client supplying a value the SERVER alone may supply: a name beginning
     * {@code caller.} is refused, and so — more strictly than the server requires — is any name containing a
     * DOT, because {@code ?selectedEvent.name} is resolved through a domain reader rather than from a bound
     * value. {@link ClientPath#refusalFor} is the floor under both, checked on every argument this class
     * sends, and the caller values this tool asks about are still obtained the only legitimate way: by
     * writing the term in the statement and letting the endpoint attach the value.
     */
    public QueryArgument argumentFor(String statement, Object[] parameters) {
        return argumentFor(statement, parameters, null);
    }

    /** As {@link #argumentFor(String, Object[])}, naming the values when the statement used {@code ?name}. */
    public QueryArgument argumentFor(String statement, Object[] parameters, String[] parameterNames) {
        QueryArgumentBuilder builder = QueryArgument.builder()
            .setDataSourceId(dataSourceId)
            .setLanguage(DQL)
            // Blanked, not as typed. The server logs the statement it is given, and a comment is the one
            // place in a statement where an operator writes prose: who they are looking at, and why. The
            // window has blanked before every send since it was written; the terminal handed the text over
            // exactly as typed, so the same note reached the log depending only on which door it came
            // through. This is that door. Blanking replaces each comment character with a space instead of
            // removing it, so a position the server reports still points at the right character, and it is
            // idempotent, so the window blanking first costs nothing.
            .setStatement(DqlComments.blank(statement))
            .setParameters(parameters)
            .setHasDqlRuntime(hasDqlRuntime)
            // The builder defaults this to FALSE, which tells the server the client has the column names
            // cached - and this tool has no cache, so it would print 'col0' for every column it was asked to
            // show. A probe prints column names or it prints nothing useful.
            .setSendMetadata(true);
        // Left unset rather than set to null or an empty array: the server reads "named" from the presence
        // of this array, and an empty one would claim a naming that is not there.
        if (parameterNames != null && parameterNames.length > 0)
            builder.setParameterNames(parameterNames);
        return builder.build();
    }

    /** Runs a statement as written, less its comments, which {@link #argumentFor} blanks before it goes. */
    public DqlResult run(String statement, Object[] parameters) {
        return run(statement, parameters, null);
    }

    /** As {@link #run(String, Object[])}, naming the values when the statement used {@code ?name}. */
    public DqlResult run(String statement, Object[] parameters, String[] parameterNames) {
        QueryArgument argument = argumentFor(statement, parameters, parameterNames);
        String refusal = ClientPath.refusalFor(argument);
        if (refusal != null)
            throw new IllegalArgumentException(refusal);
        QueryResult queryResult = ClientRuntime.await(QueryService.executeQuery(argument), timeoutMillis,
                                                      "The query");
        // Named from the statement, and only when the compiled mapping accounts for exactly the columns
        // that came back. See DqlColumnNames: this compilation is not the server's, so agreeing about the
        // shape is the whole licence to put words above the data.
        return new DqlResult(queryResult, DqlColumnNames.forStatement(
            dataSourceId, statement, queryResult == null ? 0 : queryResult.getColumnCount()));
    }

    /** Runs a statement with the server paging it. */
    public DqlResult runPaged(String statement, Object[] parameters, int limit, int offset) {
        return run(paged(statement, limit, offset), parameters);
    }

    /**
     * {@code statement} with {@code limit} and {@code offset} appended.
     *
     * <p>Separate from {@link #runPaged} and public so that what the server will be asked is testable without
     * a server — the paging is the part a reader has to be able to trust, because a wrong one does not look
     * wrong in the output.
     */
    public static String paged(String statement, int limit, int offset) {
        if (statement == null)
            throw new IllegalArgumentException("There is no statement to page.");
        if (limit <= 0)
            throw new IllegalArgumentException("A row limit must be positive; " + limit + " was given.");
        if (offset < 0)
            throw new IllegalArgumentException("A row offset cannot be negative; " + offset + " was given.");
        // Blanked BEFORE the clause is appended, which is why this is here and not only at the send.
        // "select 1 -- a note" + " limit 10" is "select 1 -- a note limit 10": the limit lands INSIDE the
        // comment, the server reads no limit at all, and every row comes back. Measured on this class. An
        // unpaged read of a large table is not a cosmetic fault here - it is how this tool once took
        // staging down - and it is exactly the failure this method's name promises to prevent.
        statement = DqlComments.blank(statement);
        String alreadyPaged = existingPagingClause(statement);
        if (alreadyPaged != null)
            throw new IllegalArgumentException(
                "This statement already ends with its own '" + alreadyPaged + "' clause, and a limit or offset"
                + " was asked for as well. Two of them is a statement nobody wrote, and honouring one of them"
                + " silently would make a paged result look complete. Drop one: the clause in the statement,"
                + " or the option.");
        String paged = statement.strip();
        if (paged.endsWith(";"))
            paged = paged.substring(0, paged.length() - 1).strip();
        return paged + " limit " + limit + (offset > 0 ? " offset " + offset : "");
    }

    /**
     * The paging keyword this statement already carries at its own top level, or null when it carries none.
     *
     * <p>Looks only at what follows the LAST closing parenthesis, which is what separates the statement's own
     * trailing clause from a subquery's. {@code ... (select id from X order by id limit 5) and agent} carries
     * no top-level paging — the limit belongs to the subquery and does not collide with an appended one —
     * while {@code ... where y in (select id from X) limit 5} does. A statement with no parentheses at all is
     * scanned whole.
     *
     * <p>Deliberately a text test rather than a parse: this module has no DQL compiler, and the consequence of
     * each error is asymmetric. Over-refusing costs the operator one flag and a clear message; under-refusing
     * sends a statement with two {@code limit} clauses, and whichever the server honours, the result looks
     * complete and is not.
     */
    public static String existingPagingClause(String statement) {
        // A word inside a comment is not a clause: "select 1 -- no limit on this" was read as a statement
        // that pages itself, and the paging was refused. Measured.
        String tail = DqlComments.blank(statement).strip().toLowerCase();
        if (tail.endsWith(";"))
            tail = tail.substring(0, tail.length() - 1).strip();
        int lastClose = tail.lastIndexOf(')');
        if (lastClose >= 0)
            tail = tail.substring(lastClose + 1);
        for (String token : tail.split("[\\s(),]+")) {
            if ("limit".equals(token))
                return "limit";
            if ("offset".equals(token))
                return "offset";
        }
        return null;
    }
}
