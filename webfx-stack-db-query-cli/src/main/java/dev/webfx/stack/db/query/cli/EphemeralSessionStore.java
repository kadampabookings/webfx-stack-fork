package dev.webfx.stack.db.query.cli;

import dev.webfx.platform.async.Future;
import dev.webfx.platform.service.SingleServiceProvider;
import dev.webfx.stack.session.Session;
import dev.webfx.stack.session.SessionService;
import dev.webfx.stack.session.SessionStore;
import dev.webfx.stack.session.spi.SessionServiceProvider;

/**
 * A session store for this tool that keeps nothing on disk and reloads nothing from it.
 *
 * <h3>The second store, and why a terminal program should not have one</h3>
 *
 * <p>The client's default is {@code LocalStorageSessionStore}, which serialises EVERY session attribute —
 * {@code userToken} and {@code userId} among them — into a properties file under {@code ~/.webfx}, one per
 * application. {@code ClientSideStateSession} reloads it in its own constructor. In a browser that is
 * ordinary: {@code LocalStorage} is the browser's, origin-scoped, and keeping a session across a reload is
 * the point. On the JRE the same code writes a plain file created with {@code createNewFile()}, so it takes
 * the umask — 644 on the machine where this was found, while this tool's own cache is 600.
 *
 * <p>It cost two things before anyone noticed it existed:
 *
 * <ul>
 *   <li><b>An anonymous run was not anonymous.</b> Declining to open this tool's own cache settled
 *       nothing, because the client had already restored a session from a store the tool never mentions.
 *       A probe asking what a signed-out visitor may read answered as whoever had last signed in.</li>
 *   <li><b>A credential, and personal data, at rest.</b> A bearer token in a world-readable file outside
 *       the directory the deny rules protect. And {@code userId} is an attribute too: for a guest the
 *       principal IS an e-mail address, so a booker's address could sit on a developer's disk, outside the
 *       database, where neither the anonymiser nor the erasure tooling reaches it.</li>
 * </ul>
 *
 * <h3>Nothing is lost by keeping nothing</h3>
 *
 * <p>This tool already has one deliberate session store — mode 600, in the configuration directory, named
 * in the deny rules — and {@link CallerSession#restore} puts its token into client state at the start of
 * every run that wants one. The second copy was redundant as well as harmful: nothing here read it, and a
 * run that needs a session says so on its command line.
 *
 * <p>So {@link #put} keeps nothing and {@link #get} answers nothing. Sessions are still CREATED through
 * the real store, because only it knows how to make one; this withholds persistence, not function.
 *
 * @author Claude Code
 */
public final class EphemeralSessionStore implements SessionStore {

    private final SessionStore delegate;

    private EphemeralSessionStore(SessionStore delegate) {
        this.delegate = delegate;
    }

    /**
     * Installs this store for the rest of the process, and removes what the previous one left behind.
     *
     * <p><b>Call it as early as the program can.</b> {@code ClientSideStateSession} reloads a persisted
     * session in its constructor, and a reload that has already happened cannot be withdrawn — which is
     * why {@link CallerSession#forgetInheritedSession()} exists as well, for the window this cannot reach.
     * Two mechanisms for one fault is not belt and braces here: this one stops the writing, that one stops
     * an already-loaded session being used, and neither covers the other's half.
     *
     * <p>The clear is the point as much as the swap. A file written by an earlier build is still a token on
     * a disk, and every run from now on is a chance to remove one.
     */
    public static void install(String origin) {
        SessionStore real = SessionService.getSessionStore();
        // SAID OUT LOUD, and only when there was something to say. A credential removed in silence is
        // indistinguishable from one that was never there, and the operator is the only party who can
        // check: the file is now behind the agent's own deny rules, so the tool reporting this is the
        // only observation left of whether the cleanup works.
        real.size().onSuccess(count -> {
            if (count != null && count > 0)
                System.out.println("🧹 [" + origin + "] Removed " + count + " session(s) left on disk"
                                   + " (~/.webfx, mode 644). This build keeps none.");
        });
        real.clear().onSuccess(ignored -> real.size().onSuccess(left -> {
            // If anything survives the clear, the store is not emptying and the swap alone cannot help.
            if (left != null && left > 0)
                System.out.println("⚠️  [" + origin + "] " + left + " session(s) SURVIVED the clear — the"
                                   + " store is not emptying, so the file keeps a session whatever this does.");
        }));
        SessionStore ephemeral = new EphemeralSessionStore(real);
        // AN INTERCEPTOR, NOT registerServiceProvider, and the difference is not stylistic.
        // SingleServiceProvider caches the resolved provider in a `proxy` field; setProvider() writes the
        // `provider` field and leaves that cache standing, while addInterceptor() sets proxy = null. So a
        // registered provider is silently ignored whenever anything resolved the service first — which
        // something does here, before boot level 1. Swapping the store appeared to work, reported no error,
        // and changed nothing: every later getSessionStore() still answered with the cached original.
        SingleServiceProvider.registerServiceInterceptor(SessionServiceProvider.class,
                                                         previous -> () -> ephemeral);
    }

    @Override
    public Session createSession(long timeout) {
        return delegate.createSession(timeout);
    }

    /** Nothing was kept, so nothing comes back — which is what stops one run riding into the next. */
    @Override
    public Future<Session> get(String id) {
        return Future.succeededFuture(null);
    }

    /** The whole point: a session token never reaches the disk. */
    @Override
    public Future<Boolean> put(Session session) {
        return Future.succeededFuture(true);
    }

    @Override
    public Future<Boolean> delete(String id) {
        return delegate.delete(id);
    }

    @Override
    public Future<Boolean> clear() {
        return delegate.clear();
    }

    /** Nothing is stored, so nothing is counted. */
    @Override
    public Future<Integer> size() {
        return Future.succeededFuture(0);
    }
}
