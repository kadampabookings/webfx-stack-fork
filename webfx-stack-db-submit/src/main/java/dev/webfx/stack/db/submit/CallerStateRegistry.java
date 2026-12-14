package dev.webfx.stack.db.submit;

import java.util.function.Supplier;

/**
 * Lets the submit path carry the caller's state across an asynchronous step, without this module knowing
 * what that state is.
 *
 * <p>The caller's state (who they are, whether their session is a verified back-office one, whether it may
 * write at all) lives in a thread local that is restored as soon as the synchronous part of a call returns.
 * The DQL submit interceptor authorizes a write BEFORE handing it to the data source, and that
 * authorization can need a database lookup (the owner of the row being updated). The hand-over then ran in
 * the lookup's callback, with no state on the thread — and the data source reads four things from it at
 * that very moment: the transaction preamble (back office or front office), the read-only-session refusal,
 * the audit actor and note, and the monitor's origin flag. A back-office room move was therefore run as a
 * front-office transaction and refused as sold out (room 1SQ3, event 1987, 2026-12-14); the statements
 * that answered synchronously never showed it.
 *
 * <p>Registry inversion, like {@link ProtectedEntityWriteRegistry}: neither this module nor the
 * interceptor's requires the session-state module (their module-info files are WebFX-generated), so the
 * module that does — the Vert.x data source provider, the reader of that state — registers how to capture
 * and restore it.
 *
 * <p>With nothing registered the work runs as it is, on whatever state the thread has: what happened
 * before this class existed. The preamble still fails closed there (no verified audience reads as the
 * front office).
 *
 * @author Bruno Salmon
 */
public final class CallerStateRegistry {

    private CallerStateRegistry() {}

    /** Captures the state of the thread it is called on, and returns work that restores it while it runs. */
    public interface Binder {
        <T> Supplier<T> bindToCurrentCaller(Supplier<T> work);
    }

    private static Binder binder;

    public static void registerBinder(Binder callerStateBinder) {
        binder = callerStateBinder;
    }

    public static boolean hasBinder() {
        return binder != null;
    }

    /**
     * Binds {@code work} to the caller whose state is on THIS thread, NOW. Call it in the synchronous part
     * of the flow, and run the returned supplier wherever the asynchronous steps end up.
     */
    public static <T> Supplier<T> bindToCurrentCaller(Supplier<T> work) {
        Binder b = binder;
        return b == null ? work : b.bindToCurrentCaller(work);
    }
}
