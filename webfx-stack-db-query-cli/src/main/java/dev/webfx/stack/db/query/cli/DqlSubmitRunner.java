package dev.webfx.stack.db.query.cli;

import dev.webfx.platform.async.Batch;
import dev.webfx.stack.com.bus.BusService;
import dev.webfx.stack.db.query.cli.WriteBatch.Pending;
import dev.webfx.stack.db.submit.SubmitArgument;
import dev.webfx.stack.db.submit.SubmitResult;
import dev.webfx.stack.db.submit.SubmitService;

import java.util.ArrayList;
import java.util.List;

/**
 * Runs a DQL write as this caller, through the same service call a browser app makes.
 *
 * <h3>The same door, which is the whole point</h3>
 *
 * <p>{@code SubmitService.executeSubmit} is where every write a client makes arrives, and where the three
 * controls that judge one are mounted: the column deny list, the row rules, and the per-entity
 * authorization. A tool that reached the database any other way would report "this caller could change
 * these rows" having passed through none of them — the same failure {@link ClientPath} exists to prevent
 * on the read side, and with the same shape: it would not error, it would succeed.
 *
 * <p><b>Nothing this class knows is told to the server.</b> {@link StatementShape} works out whether a
 * statement writes, {@link WritePreview} works out which rows it would touch, and neither travels: what is
 * sent is a statement and its values, and the server parses, classifies and judges it from scratch. A
 * client that could say "I have already checked this" would be a client that could lie about it.
 *
 * <h3>A batch is one transaction</h3>
 *
 * <p>{@link #runBatch} is how {@code begin} … {@code commit} is kept: the statements are held on this side
 * and sent as one {@link Batch}, which the server runs inside a single transaction and rolls back whole if
 * any of them fails. There is no client-held transaction on the connection, and there could not be — the
 * bus call is stateless, and a transaction left open across calls would hold a server connection for as
 * long as somebody left the window on their desk. So {@code rollback} before a commit costs nothing to
 * honour: it discards statements that were never sent.
 *
 * <h3>Row counts out, not results</h3>
 *
 * <p>Both run methods answer with plain row counts rather than with {@code SubmitResult}s, so that
 * {@code dev.webfx.stack.db.submit} stays INSIDE this module. The window is an OpenJFX executable whose
 * module graph is WebFX-generated; a reference to a submit type in its source would have to be
 * regenerated into its {@code requires} list, and what it actually wants to know is "how many rows
 * changed".
 *
 * <h3>Values travel by position only</h3>
 *
 * <p>{@link SubmitArgument} carries no parameter names — the read path's {@code QueryArgument} does, and
 * this one does not — so a write binds {@code $1, $2} and nothing else. A statement written with
 * {@code :name} is refused here, by name, rather than sent to fail at the far end with a message about
 * bind counts.
 *
 * @author Claude Code
 */
public final class DqlSubmitRunner {

    /** The language every client statement must declare; a null language is refused by the server as raw SQL. */
    public static final String DQL = DqlRunner.DQL;

    private final Object dataSourceId;
    private final long timeoutMillis;

    public DqlSubmitRunner(Object dataSourceId, long timeoutMillis) {
        this.dataSourceId = dataSourceId;
        this.timeoutMillis = timeoutMillis;
    }

    /**
     * Builds the argument a write is sent as.
     *
     * <p>No generated keys are asked for and no write intent is declared. The second is deliberate: a
     * write intent is a claim a caller makes about what its write does and where, which a server may use
     * to NARROW a grant or to catch a mismatch — never to widen anything. A measuring instrument that
     * declared one would be measuring the narrowed path rather than the one an ordinary client takes, and
     * an attacker's client would declare whatever suited it. So this sends what a client that declares
     * nothing sends, which is the worst case the controls have to handle.
     */
    public SubmitArgument argumentFor(String statement, Object[] parameters) {
        return SubmitArgument.builder()
            .setDataSourceId(dataSourceId)
            .setLanguage(DQL)
            // Blanked for the reason given on DqlRunner.argumentFor: the server logs what it is sent, and a
            // comment carries prose. It matters more on this path than on that one, because a write is the
            // statement an operator is most likely to have written a note above explaining.
            .setStatement(DqlComments.blank(statement))
            .setParameters(parameters == null ? new Object[0] : parameters)
            .build();
    }

    /**
     * Why this argument must not be sent, or null when it may be.
     *
     * <p>The CLI's own faults, refused here so that from the first byte on the wire a refusal is about the
     * caller rather than about the tool. A run that reported "refused" for a statement the tool built
     * wrongly would put that word beside a genuine authorization refusal and mean something different by
     * it.
     */
    public static String refusalFor(SubmitArgument argument) {
        if (argument == null)
            return "There is no statement to send.";
        if (!DQL.equals(argument.getLanguage()))
            return "A write from a client must be declared as DQL. A statement with no language is raw"
                   + " SQL, which the server refuses unless it is one it knows by name.";
        if (argument.getStatement() == null || argument.getStatement().isBlank())
            return "There is no statement to send.";
        return null;
    }

    /**
     * Why this statement cannot be sent as a write, or null when it can.
     *
     * <p>Separate from {@link #refusalFor} because it is about what the operator wrote rather than about
     * what this class built.
     */
    public static String refusalForStatement(String statement, boolean named) {
        if (named)
            return "A write binds its values as $1, $2 … and nothing else: the argument a write travels in"
                   + " carries no parameter names, so ':name' cannot reach the server. Number the values,"
                   + " or write them into the statement.";
        if (statement != null && DqlComments.isOnlyComments(statement))
            return "There is nothing here but a comment.";
        return null;
    }

    /**
     * Refuses to send at all unless this write is leaving the process the way a browser's does.
     *
     * <h3>Called at the send, not merely checked at build time</h3>
     *
     * <p>{@link ClientPath#submitRefusal} was written and checked, and then called by nothing but its
     * own checks — which the security review of 2026-12-09 noticed. A guard only a test calls is a
     * guard the javadoc promises and the program does not have.
     *
     * <p>What it catches is narrow and bad: a LOCAL data source, or a {@code SubmitServiceProvider}
     * that is not the remote one, would make the submit interceptor compile the statement here and run
     * it here — past the column deny list, past the row rules, past the per-entity authorization and
     * past the read-only-session rule. The tool would then report that a caller could change those rows
     * having asked nobody, which is the one answer a measuring instrument must never give.
     *
     * <p>The read path asks the same question once per connection, in {@code ClientRuntime.connectNow}.
     * This asks it per write, because the write door is a different provider from the read door and the
     * two are resolved separately. It is asked AFTER the arguments have been checked, so an empty batch
     * and a blank statement are still refused by name rather than by the path.
     *
     * <p><b>{@link ClientPath#submitPathRefusal} and not the three-argument {@code submitRefusal}</b>,
     * and the difference is a lesson rather than a detail. The first version asked for the declared
     * provider here, which means a {@code ServiceLoader.load} in THIS module — legal on the classpath,
     * where every check in this repository runs, and a {@code ServiceConfigurationError} on the module
     * path, where the window runs, because the generated {@code module-info} declares no {@code uses}
     * for it. A clean suite and a security review both passed over that line; starting the window did
     * not. The provider's class is pinned by {@code SubmitPathCheck} at build time instead.
     */
    private void refuseUnlessTheWriteDoorIsTheRealOne() {
        String pathProblem = ClientPath.submitPathRefusal(dataSourceId, BusService.bus());
        if (pathProblem != null)
            throw new IllegalStateException(pathProblem);
    }

    /**
     * Sends one write, on its own, which the server runs in a transaction of its own.
     *
     * @return how many rows it changed
     */
    public int run(String statement, Object[] parameters) {
        SubmitArgument argument = argumentFor(statement, parameters);
        String refusal = refusalFor(argument);
        if (refusal != null)
            throw new IllegalArgumentException(refusal);
        refuseUnlessTheWriteDoorIsTheRealOne();
        SubmitResult result = ClientRuntime.await(SubmitService.executeSubmit(argument), timeoutMillis,
                                                  "The write");
        return result == null ? 0 : result.getRowCount();
    }

    /**
     * Sends several writes as ONE transaction, in the order given.
     *
     * <p>Every statement is authorized, not only the first — the interceptor's own comment says so, and
     * says why: a batch is one transaction, so one unauthorized statement anywhere in it would otherwise
     * be hidden behind a legitimate one.
     *
     * @return how many rows each statement changed, in the same order
     */
    public int[] runBatch(List<Pending> writes) {
        if (writes == null || writes.isEmpty())
            throw new IllegalArgumentException("There is nothing to commit: no statement was buffered.");
        List<SubmitArgument> arguments = new ArrayList<>(writes.size());
        for (Pending write : writes) {
            SubmitArgument argument = argumentFor(write.statement(), write.parameters());
            String refusal = refusalFor(argument);
            if (refusal != null)
                throw new IllegalArgumentException(refusal);
            arguments.add(argument);
        }
        refuseUnlessTheWriteDoorIsTheRealOne();
        Batch<SubmitArgument> batch = new Batch<>(arguments.toArray(new SubmitArgument[0]));
        Batch<SubmitResult> results = ClientRuntime.await(
            SubmitService.executeSubmitBatch(batch), timeoutMillis,
            "The transaction of " + writes.size() + " statement" + (writes.size() == 1 ? "" : "s"));
        int[] rowCounts = new int[writes.size()];
        if (results != null)
            for (int i = 0; i < rowCounts.length && i < results.length(); i++)
                rowCounts[i] = results.get(i) == null ? 0 : results.get(i).getRowCount();
        return rowCounts;
    }
}
