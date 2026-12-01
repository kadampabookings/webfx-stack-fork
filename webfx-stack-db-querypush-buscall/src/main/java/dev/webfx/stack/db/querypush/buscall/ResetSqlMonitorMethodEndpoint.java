package dev.webfx.stack.db.querypush.buscall;

import dev.webfx.platform.async.Future;
import dev.webfx.stack.com.bus.call.spi.AsyncFunctionBusCallEndpoint;
import dev.webfx.stack.db.querypush.MonitorAccess;
import dev.webfx.stack.db.querypush.QueryPushService;

/**
 * Bus endpoint resetting the SQL execution metrics (cumulative counters + per-statement rollup +
 * compression) so the /monitor page can measure a fresh window. Takes no argument; the reply is TRUE
 * on success. The provider returns null when not available — client-side providers, or a caller that
 * isn't a logged-in back-office user — in which case the call fails rather than replying.

 * <p><b>Reserved to administrators</b>, through {@link MonitorAccess} — the door is held here, on the
 * caller's thread, before the service method runs at all. See that class for what these addresses hand
 * out and why the old gate ("any logged-in caller") was not one.
 *
 * @author Bruno Salmon
 */
public final class ResetSqlMonitorMethodEndpoint extends AsyncFunctionBusCallEndpoint<Object, Boolean> {

    public ResetSqlMonitorMethodEndpoint() {
        super(QueryPushServiceBusAddress.RESET_SQL_MONITOR_METHOD_ADDRESS, ignoredArgument ->
            MonitorAccess.when("resetSqlMonitor", () -> {
                Boolean result = QueryPushService.resetSqlMonitor();
                if (result == null)
                    return Future.failedFuture(new IllegalStateException("Query push monitor reset is not available"));
                return Future.succeededFuture(result);
            }));
    }
}
