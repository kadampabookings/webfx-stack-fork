package dev.webfx.stack.com.bus;

/**
 * Whether a remote caller may reach the address it is asking for, asked once at the server's entry point.
 *
 * <p><b>Why it exists.</b> Every client-originated bus call arrives at one place — {@code
 * BusCallService.listenBusEntryCalls()} — and is forwarded to whatever address the caller named. Until this
 * hook, nothing between the two asked whether that caller had any business calling that address: each
 * endpoint decided for itself, and an endpoint that forgot had no floor beneath it. This is that floor. It
 * does not replace an endpoint's own checks and cannot: it sees an address and a caller, never a target row,
 * so it can say "the back office only" and never "only this booking's owner".
 *
 * <p><b>This class holds no policy.</b> It is a hook, in the shape {@link BridgeAddressPolicy} already uses
 * from this package: the application registers an answer at boot, and the dispatch asks for one. The
 * vocabulary of tiers — who counts as a guest, a member, a back office — belongs to the application and is
 * deliberately absent here, so that the framework never has to be changed when an application's idea of its
 * audiences does. What travels across the seam is a nullable String: the reason this caller may not call this
 * address, or null when it may.
 *
 * <p><b>Opt-in per listener, because clients listen too.</b> {@code listenBusEntryCalls} is not only the
 * server's: a push client and the CLI both call it on their own address to receive what the server pushes to
 * them. A guard applied to those would refuse the server's own pushes, so only the server's listener consults
 * this — see {@code BusCallService.listenBusEntryCalls(String, boolean)}.
 *
 * <p><b>Unwired is open, and loud.</b> With no checker registered this admits everything, and the dispatch
 * says so in the log the first time it is asked. The alternative — refuse everything until somebody
 * registers — is the stronger default and the wrong one for a hook that an application may legitimately not
 * use: it would turn a missing registration into a server that answers nothing at all. What makes the
 * registration dependable is a check that fails when it is removed, not a runtime default; the wiring check
 * in {@code scripts/checks/bus-entry-guard/} is that check, and the boot log is how a reader confirms it on a
 * running server, where a regenerated-or-not build is the thing a CI check cannot see.
 *
 * <p>Registered once, at boot, before the bus accepts connections; read-only afterwards. No logging and no
 * collections — not because the browser forbids them (BridgeAddressPolicy, in this package, holds a
 * HashMap and two HashSets and compiles fine; what it cannot hold is a CONCURRENT one), but because a
 * hook with one field needs none. The browser is the reason there is no logging here.
 *
 * @author Claude Code
 */
public final class BusEntryGuard {

    /**
     * What a refused caller is told, and all they are told.
     *
     * <p>Deliberately the same sentence the application's own guards use, and deliberately saying nothing
     * about why: a caller learns that this call did not happen, not which tier they would have needed, nor
     * that the address exists at all. The dispatch falls back to this when a checker throws.
     */
    public static final String REFUSED = "This operation is not available to you";

    /** The application's answer to "may this caller call this address?". */
    @FunctionalInterface
    public interface Checker {
        /**
         * The reason this caller may not call {@code targetAddress}, or null when they may.
         *
         * <p>Called on the entry thread, inside the caller's state, so the principal and the session flags
         * are readable from it. It should be cheap and must not block: every client call passes through it.
         */
        String refusalReason(String targetAddress);

        /**
         * What this checker would decide for the CALLING caller on every address it knows, for the probe endpoint
         * {@code BusCallService} registers on a server — or null from a checker that has nothing to say, which is
         * what a lambda gets.
         *
         * <p>Plain maps, lists, strings and booleans, so that this module still needs to know nothing about what
         * a caller or an audience is. No parameter, deliberately: the caller is whoever is on the thread, and an
         * implementation must read that before anything else it does.
         */
        default java.util.Map<String, Object> describeForCaller() {
            return null;
        }
    }

    private static Checker checker;

    private BusEntryGuard() {
    }

    /**
     * Installs the application's checker. The last registration wins, which keeps a test able to swap one in
     * and out; in a running server this is called exactly once, from the boot job.
     */
    public static void registerChecker(Checker checker) {
        BusEntryGuard.checker = checker;
    }

    /** Whether an application has registered an answer. False means every call is admitted here. */
    /**
     * The one key of {@link Checker#describeForCaller} this side reads: whether the caller may also be told
     * what the process registered. The endpoint removes it before replying.
     */
    public static final String MAY_SEE_REGISTERED_KEY = "$maySeeRegistered";

    /** The registered checker's description for the calling caller; null with no checker, or one that gives none. */
    public static java.util.Map<String, Object> describeForCaller() {
        Checker c = checker;
        return c == null ? null : c.describeForCaller();
    }

    public static boolean isWired() {
        return checker != null;
    }

    /**
     * The reason this caller may not call this address, or null when they may — or when no checker is
     * registered.
     *
     * <p>Throws nothing of its own; a checker that throws is the dispatch's to catch, so that the failure is
     * logged where logging exists and the caller is still answered.
     */
    public static String refusalReason(String targetAddress) {
        Checker c = checker;
        return c == null ? null : c.refusalReason(targetAddress);
    }
}
