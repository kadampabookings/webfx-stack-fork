package dev.webfx.stack.db.querypush.buscall;

import dev.webfx.platform.async.Future;
import dev.webfx.stack.com.bus.call.spi.AsyncFunctionBusCallEndpoint;
import dev.webfx.stack.db.querypush.MonitorAccess;
import dev.webfx.stack.db.querypush.QueryPushService;
import dev.webfx.stack.db.querypush.SqlAnalyzeResultInfo;
import dev.webfx.stack.session.state.ThreadLocalStateHolder;

/**
 * Bus endpoint collecting the plan captured for a DQL statement and this client's run, <b>removing it as
 * it is returned</b>.
 *
 * <p>Status is "ready" with the plan, "pending" while the capture is in flight, "armed" while the run is
 * still awaited, and "none" when nothing matches.
 *
 * <p><b>Reserved to administrators</b>, through {@link MonitorAccess} — the door is held here, on the
 * caller's thread, before the service method runs at all.
 *
 * <p><b>The run id is read HERE, not sent by the client and not read further in.</b> Not sent, because a
 * client able to name somebody else's run id could aim a capture at them. Not further in, because
 * authorization is asynchronous: past {@code MonitorAccess.when} the caller's thread-local state has
 * already been restored, so this line is the last place it exists.
 *
 * @author Claude Code
 */
public final class GetDqlAnalyzeResultMethodEndpoint extends AsyncFunctionBusCallEndpoint<Object, SqlAnalyzeResultInfo> {

    public GetDqlAnalyzeResultMethodEndpoint() {
        super(QueryPushServiceBusAddress.GET_DQL_ANALYZE_RESULT_METHOD_ADDRESS, argument -> {
            if (!(argument instanceof String))
                return Future.failedFuture(new IllegalArgumentException("getDqlAnalyzeResult expects a DQL statement string"));
            Object runId = ThreadLocalStateHolder.getRunId();
            String armingRunId = runId == null ? null : runId.toString();
            return MonitorAccess.when("getDqlAnalyzeResult", () -> {
                SqlAnalyzeResultInfo result = QueryPushService.getDqlAnalyzeResult((String) argument, armingRunId);
                if (result == null)
                    return Future.failedFuture(new IllegalStateException("Query analyze is not available"));
                return Future.succeededFuture(result);
            });
        });
    }
}
