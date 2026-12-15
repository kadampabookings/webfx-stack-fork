package dev.webfx.stack.http.server.vertx;

import dev.webfx.platform.async.Future;
import dev.webfx.stack.com.bus.call.spi.AsyncFunctionBusCallEndpoint;
import dev.webfx.stack.db.querypush.MonitorAccess;

/**
 * The HTTP routes this process registered, in the order a request meets them. Takes no argument.
 *
 * <p>This is the live table, not a declaration: what {@code Router.getRoutes()} holds in THIS deployment,
 * including the routes whose paths come from configuration and are in no source file. Each entry carries
 * its path or regex, the methods it is restricted to (none means any), and, for the routes this module
 * registers itself, what the route is for. See {@link HttpRouteSurvey} for what it cannot say.
 *
 * <p><b>Reserved to administrators</b>, through {@link MonitorAccess#whenReadOnly} — the read-only way in,
 * because this changes nothing and the caller it was built for is a command-line session that is read-only
 * by construction, which the strict door refuses before asking who it is. Refused to everybody where no
 * application has supplied an answer. The table is not secret in the way a query plan is, most of it can
 * be found by asking the server for paths; but it is a map of the surface, so it stays with administrators.
 *
 * @author Claude Code
 */
public final class ListHttpRoutesEndpoint extends AsyncFunctionBusCallEndpoint<Object, Object> {

    public ListHttpRoutesEndpoint() {
        super(HttpRouteBus.LIST_ADDRESS, ignoredArgument ->
            MonitorAccess.whenReadOnly("listHttpRoutes", () ->
                Future.succeededFuture(HttpRouteBus.reply("routes", HttpRouteSurvey.routes()))));
    }
}
