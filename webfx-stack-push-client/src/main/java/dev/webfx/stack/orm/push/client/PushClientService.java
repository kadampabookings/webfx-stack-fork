package dev.webfx.stack.orm.push.client;

import dev.webfx.platform.console.Console;
import dev.webfx.platform.service.SingleServiceProvider;
import dev.webfx.stack.com.bus.BusHook;
import dev.webfx.stack.com.bus.BusService;
import dev.webfx.stack.com.bus.Registration;
import dev.webfx.stack.com.bus.call.BusCallService;
import dev.webfx.stack.orm.push.client.spi.PushClientServiceProvider;
import dev.webfx.stack.push.ClientPushBusAddressesSharedByBothClientAndServer;

import java.util.ServiceLoader;
import java.util.function.Function;

/**
 * @author Bruno Salmon
 */
public final class PushClientService {

    static {
        // Registering the client push ping listener. This registration is private (ie just done locally on the client
        // event bus) so not directly visible from the server event bus but the server can reach that listener by calling
        // PushServerService.pingPushClient() because the client bus call service will finally pass the arg to that
        // listener over the local client bus.
        registerPushFunction(ClientPushBusAddressesSharedByBothClientAndServer.PUSH_PING_CLIENT_LISTENER_SERVICE_ADDRESS, arg -> {
            Console.log("Received server push: " + arg);
            return null;
        });
        // But to make this work, the client bus call service must listen server calls! This takes place as soon as the
        // connection to the server is ready, or each time we reconnect to the server.
        //
        // FROM THE BUS, NOT FROM A JAVAFX PROPERTY. This used to be FXConnected.runOnEachConnected(), which
        // made this module require javafx.base and webfx-stack-session-state-client-fx — and through the
        // latter webfx-extras-action, webfx-extras-i18n, webfx-kit-util and eventually the kit launcher. So
        // every HEADLESS client that touched the push stack was resolved as if it were a desktop one: a
        // command-line program ended up requiring the JavaFX kit it has no toolkit for. The tag system has
        // no word for "a client without a viewer" (TargetTag.CLIENT covers backoffice, frontoffice, cli and
        // workerthread alike), so nothing flagged it.
        //
        // BusHook.handleOpened is the same signal with no UI attached, and it is where the bus already does
        // this kind of work: ReconnectBus re-sends the registration of every live address on that very
        // event. Added rather than set, so this does not displace a hook somebody else installed.
        BusService.bus().addHook(new BusHook() {
            @Override
            public void handleOpened() {
                getProvider().listenServerPushCalls(); // Register this client over the bus for push notifications
            }
        });
    }

    public static PushClientServiceProvider getProvider() {
        return SingleServiceProvider.getProvider(PushClientServiceProvider.class, () -> ServiceLoader.load(PushClientServiceProvider.class));
    }

    public static <A, R> Registration registerPushFunction(String address, Function<A, R> javaFunction) {
        return BusCallService.registerBusCallEndpoint(address, javaFunction);
    }

}
