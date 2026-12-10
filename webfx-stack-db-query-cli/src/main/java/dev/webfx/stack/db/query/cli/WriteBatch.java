package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.db.submit.SubmitArgument;

import java.util.ArrayList;
import java.util.List;

/**
 * The writes of one {@code begin} … {@code commit}, held on this side until they are sent together.
 *
 * <h3>It is not the transaction a database tool normally means, and the two differences matter</h3>
 *
 * <p>A bus call is stateless, so there is no connection to hold a transaction open on — and there must not
 * be one: a transaction left open across calls would hold a server connection for as long as somebody left
 * the window on their desk. So what {@code begin} opens is a LIST, and what {@code commit} does is send it
 * as one {@link dev.webfx.platform.async.Batch}, which the server runs inside a single transaction and
 * rolls back whole if any statement in it fails. Atomicity is real; the rest is not the same thing:
 *
 * <ul>
 *   <li><b>A read between begin and commit does not see the pending writes.</b> Nothing has been sent, so
 *       the database does not know about them. In a tool with a server-side transaction it would.</li>
 *   <li><b>{@code rollback} discards statements that were never sent.</b> It undoes nothing, because
 *       nothing happened. After a commit there is no rollback at all — the transaction is over by the
 *       time the answer comes back.</li>
 * </ul>
 *
 * <p>Both are said in the window rather than left to be discovered, because each looks like the familiar
 * thing until the moment it matters.
 *
 * <h3>Why buffer at all, then</h3>
 *
 * <p>For the atomicity, which is the half that IS real: five writes that must land together land together,
 * and a refusal on the fourth leaves the first three undone. That is the property a repair script needs,
 * and running five statements one at a time cannot offer it.
 *
 * @author Claude Code
 */
public final class WriteBatch {

    /** A word typed where a statement goes, which this tool answers itself rather than sending. */
    public enum Command {
        BEGIN, COMMIT, ROLLBACK
    }

    /**
     * The command this statement is, or null when it is a statement for the server.
     *
     * <p>Recognised before anything else is asked of the text, and deliberately a SHORT vocabulary:
     * {@code begin}, {@code commit} and {@code rollback}, each optionally followed by {@code transaction}
     * or {@code work}, which is what fingers trained on other tools add. Anything else — {@code savepoint},
     * {@code set transaction isolation}, a nested {@code begin} — is not quietly accepted as one of these:
     * it goes to the server as a statement and is refused there, which is a truthful answer. A tool that
     * silently treated {@code savepoint x} as a no-op would be the worst of both.
     */
    public static Command commandIn(String statement) {
        if (statement == null)
            return null;
        String text = DqlComments.blank(statement).strip();
        while (text.endsWith(";"))
            text = text.substring(0, text.length() - 1).strip();
        String[] words = text.toLowerCase().split("\\s+");
        if (words.length == 0 || words.length > 2)
            return null;
        if (words.length == 2 && !"transaction".equals(words[1]) && !"work".equals(words[1]))
            return null;
        switch (words[0]) {
            case "begin": return Command.BEGIN;
            case "commit": return Command.COMMIT;
            case "rollback": return Command.ROLLBACK;
            default: return null;
        }
    }

    /**
     * One buffered write, with everything needed to send it and to say what it was.
     *
     * @param statement what will be sent — which, after a preview, is the bounded form rather than what
     *                  the operator typed
     * @param typed     what the operator typed, for showing back; the same text when nothing was bound
     * @param rowCount  how many rows the preview said it would change, or -1 when it was not previewed
     */
    public record Pending(String statement, String typed, Object[] parameters, int rowCount) {
    }

    private final List<Pending> pending = new ArrayList<>();
    private boolean open;
    private String caller;

    /** Whether a transaction is open, so a write would be buffered rather than sent. */
    public boolean isOpen() {
        return open;
    }

    /** How many writes are waiting to be committed. */
    public int size() {
        return pending.size();
    }

    /** The writes waiting to be committed, in the order they were added. */
    public List<Pending> pending() {
        return List.copyOf(pending);
    }

    /**
     * Opens one.
     *
     * <p>A second {@code begin} is refused rather than ignored: in a tool where {@code begin} is a word
     * typed in a scratchpad, "it was already open" is far likelier to mean the operator lost track of what
     * is buffered than that they meant to nest anything — and the buffer they have lost track of is about
     * to be committed.
     */
    public void begin(String caller) {
        if (open)
            throw new IllegalStateException(
                "A transaction is already open, with " + describeSize() + " waiting. Commit it, or roll it"
                + " back, before beginning another.");
        open = true;
        this.caller = caller;
    }

    /**
     * Who opened it, as the window named them — and the reason this class knows anything about callers.
     *
     * <h3>A buffered write is sent LATER, and "later" is long enough to become somebody else</h3>
     *
     * <p>An immediate write holds one connection for its preview, its confirmation and its send, so what
     * the dialog said and what went out are by construction the same session's. A buffered one does not:
     * the confirmation happened on one run and the commit happens on another, and in between the window
     * is an ordinary window whose caller can be changed.
     *
     * <p>The consequence is not a cosmetic mislabel. A write authorized as a back-office administrator
     * while the dialog said "member" records, in a tool whose entire output is "could THIS caller do
     * THIS", that the member could — a false negative indistinguishable from a true one, and rows
     * changed under a principal nobody confirmed. So the caller is captured here and the commit refuses
     * when it has moved. Found by the security review of 2026-12-09, in the first version of this class.
     */
    public String caller() {
        return caller;
    }

    /** Buffers one write. */
    public void add(Pending write) {
        if (!open)
            throw new IllegalStateException("No transaction is open, so there is nothing to add this to.");
        pending.add(write);
    }

    /**
     * Closes the transaction and hands back what to send.
     *
     * <p>The buffer is cleared BEFORE the statements are sent, by handing them out and keeping nothing:
     * a send that fails leaves the window with no transaction open, which is the state that matches what
     * happened — the server rolled the whole batch back, and keeping the statements would invite a second
     * commit of work whose first attempt the operator has not yet read.
     */
    public List<Pending> commit() {
        if (!open)
            throw new IllegalStateException("No transaction is open, so there is nothing to commit.");
        if (pending.isEmpty()) {
            open = false;
            throw new IllegalStateException("The transaction is empty: no write was run since it began.");
        }
        List<Pending> sending = List.copyOf(pending);
        pending.clear();
        open = false;
        caller = null;
        return sending;
    }

    /** Closes the transaction and discards what was buffered, returning it so the window can say what went. */
    public List<Pending> rollback() {
        if (!open)
            throw new IllegalStateException("No transaction is open, so there is nothing to roll back.");
        List<Pending> discarded = List.copyOf(pending);
        pending.clear();
        open = false;
        caller = null;
        return discarded;
    }

    /** The arguments one commit sends, in order. */
    public static List<SubmitArgument> argumentsFor(List<Pending> writes, DqlSubmitRunner runner) {
        List<SubmitArgument> arguments = new ArrayList<>(writes.size());
        for (Pending write : writes)
            arguments.add(runner.argumentFor(write.statement(), write.parameters()));
        return arguments;
    }

    /** {@code 3 writes}, or {@code 1 write} — for a sentence. */
    public String describeSize() {
        return pending.size() + (pending.size() == 1 ? " write" : " writes");
    }
}
