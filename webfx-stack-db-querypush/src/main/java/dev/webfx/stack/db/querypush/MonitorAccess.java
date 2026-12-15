package dev.webfx.stack.db.querypush;

import dev.webfx.platform.async.Future;

import java.util.function.Supplier;

/**
 * Who may reach the monitoring addresses. <b>Refuses everybody until an application says otherwise.</b>
 *
 * <h3>What this closes</h3>
 *
 * <p>The monitoring endpoints were gated on {@code getMonitorInfo} returning null for a caller with no
 * logged-in user id, and on nothing else. That test never looks at the principal — it asks whether one
 * field is null or the logout sentinel — so every session a server mints passed it: an ordinary member, and
 * a guest holding a booking link. What such a caller could reach is not a list of statement timings:
 *
 * <ul>
 *   <li><b>Query plans containing other people's values.</b> A captured plan prints its bound parameters in
 *       clear — {@code Index Cond: (lower(email) = 'someone@example.org')} — and the read-scope arrays with
 *       them. The earlier fix that replaced the parameter DISPLAY with a count did not touch the plan text.</li>
 *   <li><b>Cancelling in-flight writes</b>, since submits are registered with their cancel handle too.</li>
 *   <li><b>Resetting the monitor</b>, and reading {@code pg_stat_activity} statement text.</li>
 * </ul>
 *
 * <h3>Why a hook rather than a check</h3>
 *
 * <p>Because the answer is not this layer's to give. "An administrator" is a question about an application's
 * own data — for Modality, a row in a table this module has never heard of — and the lookup is asynchronous
 * while these methods are not. So this holds the DOOR and an application supplies the ANSWER.
 *
 * <h3>Fail closed, deliberately</h3>
 *
 * <p>With no guard registered, every call is refused. The alternative — admit everybody until somebody
 * remembers to register one — is exactly the shape of the hole being closed, and it fails in the direction
 * nobody notices. A deployment that wants these endpoints registers a guard; one that does not gets a
 * refusal it can read in the log, which is a visible failure rather than a silent exposure.
 *
 * <p><b>Call {@link #when} on the caller's thread</b>, before anything asynchronous. The caller's state is
 * restored as soon as the synchronous part of a bus call returns, so a guard that reads it later reads
 * somebody else's, or nothing.
 *
 * @author Claude Code
 */
public final class MonitorAccess {

    /**
     * What an unregistered or refusing guard tells the caller.
     *
     * <p>One sentence for every refusal, naming no check. Which fence stopped a caller is for the server's
     * log; telling the caller would turn the gate into an oracle about its own configuration.
     */
    public static final String REFUSAL = "Monitoring is reserved to administrators.";

    /** The answer this layer cannot give. Registered by an application that knows what an administrator is. */
    public interface Guard {

        /**
         * Runs {@code work} for a caller who may monitor, and refuses everybody else.
         *
         * @param operation which address is asking, for the log line of a refusal — never shown to the caller
         * @param work      what to do once allowed; it must NOT be started otherwise
         */
        <T> Future<T> when(String operation, Supplier<Future<T>> work);

        /**
         * The same question for an address that only READS and changes nothing, in this process or anywhere
         * else — see {@link MonitorAccess#whenReadOnly}.
         *
         * <p><b>The default is {@link #when}</b>, the strict answer: a guard that says nothing about reads
         * treats them as it treats everything, so no application gets a wider door by not having thought
         * about it. An application widens it by overriding this, deliberately.
         */
        default <T> Future<T> whenReadOnly(String operation, Supplier<Future<T>> work) {
            return when(operation, work);
        }
    }

    private static Guard guard;

    private MonitorAccess() {
    }

    /**
     * Installs the guard for this server, at boot.
     *
     * <p>Last registration wins, and a null one puts the door back to refusing everybody — which is the only
     * safe meaning for "no guard", and keeps a half-finished boot from being the permissive state.
     */
    public static void setGuard(Guard newGuard) {
        guard = newGuard;
    }

    /** Whether an application has supplied an answer. For a boot log line, not for a decision. */
    public static boolean hasGuard() {
        return guard != null;
    }

    /** Runs {@code work} if the caller may monitor. MUST be called on the caller's thread. */
    public static <T> Future<T> when(String operation, Supplier<Future<T>> work) {
        Guard current = guard;
        if (current == null)
            return Future.failedFuture(REFUSAL);
        return current.when(operation, work);
    }

    /**
     * Runs {@code work} if the caller may READ what the server knows about itself. MUST be called on the
     * caller's thread.
     *
     * <h3>Why a second way in</h3>
     *
     * <p>{@link #when} is asked by addresses that cancel statements, arm an analyze or reset counters, and a
     * guard is right to refuse those to a session that is read-only by construction. An address that reads a
     * table already in memory and changes nothing has no such reason, and some of its real callers are
     * exactly those sessions: a command-line tool signs in on a read-only one. So the guard is asked a
     * different question here, and may answer it differently.
     *
     * <p><b>It is for an address that changes NOTHING</b> — not the database, not a counter, not anything
     * armed for later. One that mutates must go through {@link #when}; putting it here to reach a caller
     * {@code when} refuses would be the hole this class was written to close. Fails closed exactly as
     * {@code when} does: no guard, no answer.
     */
    public static <T> Future<T> whenReadOnly(String operation, Supplier<Future<T>> work) {
        Guard current = guard;
        if (current == null)
            return Future.failedFuture(REFUSAL);
        return current.whenReadOnly(operation, work);
    }
}
