package dev.webfx.stack.http.server.vertx;

import dev.webfx.platform.async.Future;
import dev.webfx.stack.com.bus.call.spi.AsyncFunctionBusCallEndpoint;
import dev.webfx.stack.db.querypush.MonitorAccess;

/**
 * Which routes a request WOULD be offered to, in order, without sending it.
 *
 * <p>Argument: the method and the path, then optionally the host and the Accept header — as an array, or
 * as one string of words ({@code "POST /rest/audio/upload"}). The host matters only to routes restricted
 * to a virtual host; the Accept header only to whether the single-page fallback would answer with the
 * application shell. Reply: the routes offered the request, each as {@link ListHttpRoutesEndpoint} lists
 * it, and the status Vert.x gives if every one of them passes the request on.
 *
 * <p><b>Nothing is dispatched</b>, which is the whole reason this is a bus endpoint and not an HTTP method:
 * most routes here accept any method, so a probing request would run the handler it asks about
 * ({@link HttpRouteSurvey}). A path that normalisation would change is refused, not guessed at.
 *
 * <p><b>Reserved to administrators</b>, through {@link MonitorAccess#whenReadOnly} (see
 * {@link ListHttpRoutesEndpoint} for why that way in); the door is held on the caller's thread before the
 * argument is read.
 *
 * @author Claude Code
 */
public final class ProbeHttpRouteEndpoint extends AsyncFunctionBusCallEndpoint<Object, Object> {

    public ProbeHttpRouteEndpoint() {
        super(HttpRouteBus.PROBE_ADDRESS, argument ->
            MonitorAccess.whenReadOnly("probeHttpRoute", () -> {
                String[] words = HttpRouteBus.words(argument);
                return Future.succeededFuture(HttpRouteBus.reply("probe", HttpRouteSurvey.match(
                    HttpRouteBus.word(words, 0), HttpRouteBus.word(words, 1),
                    HttpRouteBus.word(words, 2), HttpRouteBus.word(words, 3))));
            }));
    }
}
