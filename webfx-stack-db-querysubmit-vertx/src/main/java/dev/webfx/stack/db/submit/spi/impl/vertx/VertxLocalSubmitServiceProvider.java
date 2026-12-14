package dev.webfx.stack.db.submit.spi.impl.vertx;

import dev.webfx.stack.db.datasource.DBMS;
import dev.webfx.stack.db.datasource.LocalDataSource;
import dev.webfx.stack.db.querysubmit.VertxLocalPostgresQuerySubmitServiceProvider;
import dev.webfx.stack.db.querysubmit.VertxLocalQuerySubmitServiceProvider;
import dev.webfx.stack.db.submit.CallerStateRegistry;
import dev.webfx.stack.db.submit.spi.SubmitServiceProvider;
import dev.webfx.stack.db.submit.spi.impl.LocalSubmitServiceProvider;
import dev.webfx.stack.session.state.StateAccessor;
import dev.webfx.stack.session.state.ThreadLocalStateHolder;

import java.util.function.Supplier;

/**
 * @author Bruno Salmon
 */
public final class VertxLocalSubmitServiceProvider extends LocalSubmitServiceProvider {

    // Tells the submit path how to carry the caller's state across an asynchronous authorization, so
    // that the data source below still reads it when the write finally reaches it (the preamble, the
    // read-only-session refusal, the audit actor). Registered here because this class is the registered
    // SubmitServiceProvider: it is loaded before any interceptor can wrap it, so before the first submit.
    // An anonymous class, not a lambda: the method is generic. See CallerStateRegistry.
    static {
        CallerStateRegistry.registerBinder(new CallerStateRegistry.Binder() {
            @Override
            public <T> Supplier<T> bindToCurrentCaller(Supplier<T> work) {
                Object captured = ThreadLocalStateHolder.getThreadLocalState();
                // A caller with no state (a server job) is given an EMPTY one, not left on whatever the
                // completing thread carries: runWithState leaves the thread alone for a null state, and
                // a future completed inside somebody else's synchronous portion would then run this
                // write as that somebody. An empty state is what the server's own work runs with.
                Object callerState = captured != null ? captured : StateAccessor.createEmptyState();
                return () -> ThreadLocalStateHolder.runWithState(callerState, work);
            }
        });
    }

    @Override
    protected SubmitServiceProvider createLocalConnectedSubmitService(LocalDataSource localDataSource) {
        if (localDataSource.getDBMS() == DBMS.POSTGRES)
            return new VertxLocalPostgresQuerySubmitServiceProvider(localDataSource, true);
        return new VertxLocalQuerySubmitServiceProvider(localDataSource);
    }

}
