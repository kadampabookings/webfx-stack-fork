package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.db.query.cli.WriteBatch.Command;
import dev.webfx.stack.db.query.cli.WriteBatch.Pending;

import java.util.List;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * That {@code begin} … {@code commit} holds exactly the writes it was given, and refuses the states that
 * would lose track of them.
 *
 * <h3>What is worth checking here</h3>
 *
 * <p>Not the happy path, which is a list. The states where a buffer stops being trustworthy: a second
 * {@code begin} over one that already holds writes, a {@code commit} of a buffer nobody added to, a
 * {@code rollback} with nothing open — and, above all, that a word NOT in the short vocabulary goes to the
 * server as a statement rather than being treated as a no-op. {@code savepoint x} quietly ignored would be
 * the worst outcome available: the operator believes there is a point to return to, and there is not.
 *
 * @author Claude Code
 */
public final class WriteBatchCheck {

    private static Pending write(String statement) {
        return new Pending(statement, statement, new Object[0], 1);
    }

    public static void main(String[] args) {
        section("The three words this tool answers itself");
        check("begin", WriteBatch.commandIn("begin") == Command.BEGIN);
        check("commit", WriteBatch.commandIn("commit") == Command.COMMIT);
        check("rollback", WriteBatch.commandIn("rollback") == Command.ROLLBACK);
        check("case does not matter", WriteBatch.commandIn("COMMIT") == Command.COMMIT);
        check("surrounding space does not matter",
              WriteBatch.commandIn("  \n begin \n ") == Command.BEGIN);
        check("a trailing semicolon does not matter, because fingers add one",
              WriteBatch.commandIn("commit;") == Command.COMMIT);
        check("nor several", WriteBatch.commandIn("commit;;") == Command.COMMIT);
        check("'begin transaction' is the same word",
              WriteBatch.commandIn("begin transaction") == Command.BEGIN);
        check("and 'commit work'", WriteBatch.commandIn("commit work") == Command.COMMIT);
        check("a comment above it does not hide it",
              WriteBatch.commandIn("/* here goes */ commit") == Command.COMMIT);

        section("And everything else goes to the server, which is the important half");
        // A savepoint silently treated as a no-op is the worst outcome available: the operator believes
        // there is a point to return to, and there is not. So it is NOT a command here, and is sent.
        check("savepoint is not one of them", WriteBatch.commandIn("savepoint before_the_fix") == null);
        check("nor an isolation level",
              WriteBatch.commandIn("set transaction isolation level serializable") == null);
        check("nor a three-word begin", WriteBatch.commandIn("begin deferred transaction") == null);
        check("nor a word that merely starts with one", WriteBatch.commandIn("beginning") == null);
        check("nor a statement", WriteBatch.commandIn("select id from Document") == null);
        check("nor a write", WriteBatch.commandIn("delete Document where id in (1)") == null);
        check("nothing is not a command", WriteBatch.commandIn("") == null);
        check("null is not a command", WriteBatch.commandIn(null) == null);
        check("a block of nothing but a comment is not a command",
              WriteBatch.commandIn("// commit this later") == null);

        section("Opening, filling, committing");
        WriteBatch batch = new WriteBatch();
        check("nothing is open to start with", !batch.isOpen());
        check("and nothing is waiting", batch.size() == 0);
        batch.begin("alice · staging.example");
        check("begin opens one", batch.isOpen());
        check("and remembers who opened it", "alice · staging.example".equals(batch.caller()));
        batch.add(write("delete Document where id in (1)"));
        batch.add(write("delete Document where id in (2)"));
        check("two writes are waiting", batch.size() == 2);
        check("and they are readable in order",
              batch.pending().get(0).statement().endsWith("(1)")
              && batch.pending().get(1).statement().endsWith("(2)"));
        check("what is handed out cannot be altered behind the buffer's back",
              isImmutable(batch.pending()));
        List<Pending> sending = batch.commit();
        check("commit hands back what to send", sending.size() == 2);
        check("and closes the transaction", !batch.isOpen());
        // Cleared BEFORE the send, so a send that fails cannot be committed a second time by somebody who
        // has not yet read what happened to the first attempt.
        check("and keeps nothing, so a failed send cannot be re-committed", batch.size() == 0);

        section("Rolling back discards statements that were never sent");
        WriteBatch rolled = new WriteBatch();
        rolled.begin("alice · staging.example");
        rolled.add(write("update Document set confirmed=true where id in (3)"));
        List<Pending> discarded = rolled.rollback();
        check("it says what it discarded", discarded.size() == 1);
        check("the buffer is empty", rolled.size() == 0);
        check("and the transaction is closed", !rolled.isOpen());

        section("Who opened it is kept, and let go the moment it closes");
        // A BUFFERED WRITE IS SENT LATER, and later is long enough to become somebody else. The window
        // confirms a write as one caller and commits it on another run, so the identity it goes out as
        // is whatever is selected at commit time. Capturing it here is what lets that be refused. The
        // first version of this class had no caller at all; the security review of 2026-12-09 found it.
        WriteBatch kept = new WriteBatch();
        check("a transaction nobody opened names nobody", kept.caller() == null);
        kept.begin("alice · staging.example");
        kept.add(write("delete Document where id in (7)"));
        check("while open it names who opened it", "alice · staging.example".equals(kept.caller()));
        kept.commit();
        check("a committed transaction names nobody, so the next one cannot inherit it",
              kept.caller() == null);
        WriteBatch letGo = new WriteBatch();
        letGo.begin("bob · staging.example");
        letGo.rollback();
        check("and neither does a rolled-back one", letGo.caller() == null);

        section("The states that would lose track of what is buffered");
        WriteBatch second = new WriteBatch();
        second.begin("alice · staging.example");
        second.add(write("delete Document where id in (9)"));
        check("a second begin is refused rather than ignored",
              refuses(() -> second.begin("alice · staging.example")));
        check("and the refusal says how much is waiting",
              messageOf(() -> second.begin("alice · staging.example")).contains("1 write"));
        // The caller's own identity is NOT what makes a second begin wrong -- losing track of what is
        // buffered is -- so the refusal holds whoever asks for it.
        check("and a second begin by somebody ELSE is refused for the same reason",
              refuses(() -> second.begin("bob · staging.example")));
        WriteBatch unopened = new WriteBatch();
        check("adding with nothing open is refused",
              refuses(() -> unopened.add(write("delete Document where id in (1)"))));
        check("committing with nothing open is refused", refuses(unopened::commit));
        check("rolling back with nothing open is refused", refuses(unopened::rollback));
        WriteBatch empty = new WriteBatch();
        empty.begin("alice · staging.example");
        check("committing a transaction nobody wrote in is refused", refuses(empty::commit));
        check("and that refusal still closes it, so the window is not stuck", !empty.isOpen());

        section("What one commit sends");
        DqlSubmitRunner runner = new DqlSubmitRunner("MDS", 1000);
        List<dev.webfx.stack.db.submit.SubmitArgument> arguments = WriteBatch.argumentsFor(
            List.of(write("delete Document where id in (1)"),
                    write("delete Document where id in (2)")), runner);
        check("one argument per write", arguments.size() == 2);
        check("in the same order", arguments.get(0).getStatement().endsWith("(1)")
              && arguments.get(1).getStatement().endsWith("(2)"));
        check("each declared as DQL",
              DqlSubmitRunner.DQL.equals(arguments.get(0).getLanguage())
              && DqlSubmitRunner.DQL.equals(arguments.get(1).getLanguage()));
        check("and each passing the floor the runner checks itself against",
              DqlSubmitRunner.refusalFor(arguments.get(0)) == null
              && DqlSubmitRunner.refusalFor(arguments.get(1)) == null);

        System.exit(report("WriteBatchCheck"));
    }

    private static boolean isImmutable(List<Pending> list) {
        try {
            list.add(write("delete Document where id in (99)"));
            return false;
        } catch (UnsupportedOperationException immutable) {
            return true;
        }
    }

    private static boolean refuses(Runnable action) {
        return messageOf(action) != null;
    }

    private static String messageOf(Runnable action) {
        try {
            action.run();
            return null;
        } catch (IllegalStateException refused) {
            return refused.getMessage();
        }
    }
}
