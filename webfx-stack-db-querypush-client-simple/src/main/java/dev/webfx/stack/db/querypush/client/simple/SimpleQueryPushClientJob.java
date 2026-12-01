package dev.webfx.stack.db.querypush.client.simple;

import dev.webfx.platform.boot.spi.ApplicationModuleBooter;
import dev.webfx.platform.meta.Meta;
import dev.webfx.stack.db.querypush.client.QueryPushClientService;
import dev.webfx.stack.com.bus.Registration;
import dev.webfx.stack.db.querypush.spi.impl.remote.LocalOrRemoteQueryPushServiceProvider;

/**
 * @author Bruno Salmon
 */
public final class SimpleQueryPushClientJob implements ApplicationModuleBooter {

    private Registration registration;

    @Override
    public String getModuleName() {
        return "webfx-stack-db-querypush-client-simple";
    }

    @Override
    public int getBootLevel() {
        return COMMUNICATION_REGISTER_BOOT_LEVEL;
    }

    /**
     * Registers the consumer that receives pushed query results — <b>except in a command-line program</b>.
     *
     * <h3>Why a CLI is different</h3>
     *
     * <p>Registering a consumer registers a handler on the bus, and instantiating the bus is enough to open
     * the connection. An application wants that: it knows its server from its configuration, and connecting
     * while the rest of it initializes is time well spent. A command-line program does not know its server
     * yet. It is told which one on the command line, or by whatever the operator picks in a window, and
     * both happen AFTER this boot level — so connecting here dials whatever the configuration defaults to,
     * which is {@code localhost:80}, and {@code BusServiceProviderBase} then keeps that bus for the life of
     * the process. Every later connection reuses it, and the program cannot reach any server at all.
     *
     * <p>{@link BusCallModuleBooter} already makes exactly this distinction for the bus-call endpoints,
     * deferring them in a CLI and registering them when a command turns out to need the server. This is the
     * same rule for the one endpoint that was registering itself outside that arrangement.
     *
     * <p>Nothing is lost by skipping it: a CLI that wants pushes registers the same two addresses itself
     * once it has connected and knows its run id, which is the only moment the client's own push address can
     * be computed.
     */
    @Override
    public void bootModule() {
        if (Meta.isCLI())
            return;
        registration = QueryPushClientService.registerQueryPushClientConsumer(LocalOrRemoteQueryPushServiceProvider::onQueryPushResultReceived);
    }

    @Override
    public void exitModule() {
        if (registration != null)
            registration.unregister();
    }
}
