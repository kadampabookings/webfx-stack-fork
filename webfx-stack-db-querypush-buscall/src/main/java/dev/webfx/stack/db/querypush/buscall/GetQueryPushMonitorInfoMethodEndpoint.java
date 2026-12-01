package dev.webfx.stack.db.querypush.buscall;

import dev.webfx.platform.async.Future;
import dev.webfx.stack.com.bus.call.spi.AsyncFunctionBusCallEndpoint;
import dev.webfx.stack.db.querypush.QueryPushMonitorInfo;
import dev.webfx.stack.db.querypush.MonitorAccess;
import dev.webfx.stack.db.querypush.QueryPushService;

/**
 * Bus endpoint exposing the query-push monitoring snapshot (connected push clients + active
 * push queries) to administration consoles. The provider returns null when the snapshot isn't
 * available — client-side providers, or a caller that isn't a logged-in back-office user — in
 * which case the call fails rather than replying with an empty payload.

 * <p><b>Reserved to administrators</b>, through {@link MonitorAccess} — the door is held here, on the
 * caller's thread, before the service method runs at all. See that class for what these addresses hand
 * out and why the old gate ("any logged-in caller") was not one.
 *
 * @author Bruno Salmon
 */
public final class GetQueryPushMonitorInfoMethodEndpoint extends AsyncFunctionBusCallEndpoint<Object, QueryPushMonitorInfo> {

    public GetQueryPushMonitorInfoMethodEndpoint() {
        super(QueryPushServiceBusAddress.GET_MONITOR_INFO_METHOD_ADDRESS, ignoredArgument ->
            MonitorAccess.when("getMonitorInfo", () -> {
                QueryPushMonitorInfo monitorInfo = QueryPushService.getMonitorInfo();
                if (monitorInfo == null)
                    return Future.failedFuture(new IllegalStateException("Query push monitor info is not available"));
                return Future.succeededFuture(monitorInfo);
            }));
    }
}
