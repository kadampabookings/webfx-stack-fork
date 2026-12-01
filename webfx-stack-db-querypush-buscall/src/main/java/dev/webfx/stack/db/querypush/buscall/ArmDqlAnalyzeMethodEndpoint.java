package dev.webfx.stack.db.querypush.buscall;

import dev.webfx.platform.async.Future;
import dev.webfx.stack.com.bus.call.spi.AsyncFunctionBusCallEndpoint;
import dev.webfx.stack.db.querypush.MonitorAccess;
import dev.webfx.stack.db.querypush.QueryPushService;
import dev.webfx.stack.session.state.ThreadLocalStateHolder;

/**
 * Bus endpoint arming a DQL statement so that the next run of it BY THIS CLIENT PROCESS is captured and
 * explained — the plan of the SQL the server actually produced for it, read scope included.
 *
 * <p>The arm is on the DQL rather than on the SQL because the SQL is what the scope makes of it, which is
 * the thing being measured and so cannot be named in advance.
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
public final class ArmDqlAnalyzeMethodEndpoint extends AsyncFunctionBusCallEndpoint<Object, Boolean> {

    public ArmDqlAnalyzeMethodEndpoint() {
        super(QueryPushServiceBusAddress.ARM_DQL_ANALYZE_METHOD_ADDRESS, argument -> {
            if (!(argument instanceof String))
                return Future.failedFuture(new IllegalArgumentException("armDqlAnalyze expects a DQL statement string"));
            Object runId = ThreadLocalStateHolder.getRunId();
            String armingRunId = runId == null ? null : runId.toString();
            return MonitorAccess.when("armDqlAnalyze", () -> {
                Boolean result = QueryPushService.armDqlAnalyze((String) argument, armingRunId);
                if (result == null)
                    return Future.failedFuture(new IllegalStateException("Query analyze is not available"));
                return Future.succeededFuture(result);
            });
        });
    }
}
