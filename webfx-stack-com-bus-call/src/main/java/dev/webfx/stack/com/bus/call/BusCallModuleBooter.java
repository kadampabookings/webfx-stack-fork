package dev.webfx.stack.com.bus.call;

import dev.webfx.platform.boot.spi.ApplicationModuleBooter;
import dev.webfx.platform.meta.Meta;
import dev.webfx.platform.util.collection.Collections;
import dev.webfx.stack.com.bus.BusService;
import dev.webfx.stack.com.bus.call.spi.BusCallEndpoint;

import java.util.Comparator;
import java.util.List;
import java.util.ServiceLoader;

/**
 * @author Bruno Salmon
 */
public final class BusCallModuleBooter implements ApplicationModuleBooter {

    @Override
    public String getModuleName() {
        return "webfx-stack-com-bus-call";
    }

    @Override
    public int getBootLevel() {
        return COMMUNICATION_REGISTER_BOOT_LEVEL;
    }

    /**
     * The endpoints a command-line program has not registered yet; null once registered, and null throughout in an
     * application, which registers them at boot as it always has.
     */
    private static List<BusCallEndpoint> deferredEndpoints;

    /**
     * Every endpoint this process registered, as {@code address -> implementation class}, in address order.
     *
     * <p><b>Why keep what the boot log already printed.</b> This is the only place that holds the whole set:
     * {@link BusCallService#registerBusCallEndpoint} hands each address straight to the bus, which keeps
     * handlers rather than an inventory, and the same call registers the client's push functions, so even a
     * bus-side registry would not be a list of the server's operations. A catalogue built any other way is a
     * second opinion -- a source scan reports what some tree would wire, a generated metafile what the last
     * {@code webfx update} thought, and this server's deploy does not run one. This list is what this process
     * actually answers on.
     *
     * <p>Strings rather than the endpoints themselves, deliberately: an endpoint holds its function, and a
     * function closes over whatever its module gave it. Nothing that reads a catalogue needs that, and a
     * static list of live endpoints would keep every one of them reachable for the life of the process.
     *
     * <p>Assigned once, during the boot, and never mutated afterwards -- so it needs no synchronisation and no
     * concurrent collection, which matters because this class compiles for the GWT client too, where the
     * emulated JRE has no {@code CopyOnWriteArrayList}.
     */
    private static List<String> registeredEndpoints = java.util.Collections.emptyList();

    /**
     * Every endpoint registered in this process, each as {@code address -> implementation class}.
     *
     * <p>Empty before the boot of this module, and on a command-line program until
     * {@link #registerDeferredEndpoints()} runs: a CLI keeps its endpoints aside rather than registering them,
     * and until it does, this process has registered nothing. That is the honest answer, not a defect -- the
     * list says what is registered, not what could be.
     */
    public static List<String> getRegisteredEndpoints() {
        return registeredEndpoints;
    }

    @Override
    public void bootModule() {
        List<BusCallEndpoint> endpoints = Collections.listOf(ServiceLoader.load(BusCallEndpoint.class));
        endpoints.sort(Comparator.comparing(BusCallEndpoint::getAddress));
        boolean deferred = Meta.isCLI();
        StringBuilder sb = new StringBuilder();
        for (BusCallEndpoint<?, ?> endpoint : endpoints)
            sb.append(sb.length() == 0 ? endpoints.size() + " endpoints provided for addresses:\n - " : "\n - ").append(toText(endpoint));
        if (deferred && sb.length() > 0)
            sb.append("\n(registered on first use, this being a command-line program)");
        log(sb.toString());

        // Registering an endpoint registers a handler on the bus, and instantiating the bus is enough to open the
        // connection — so the loop below is itself what connects, and the explicit BusService.bus() after it has only
        // ever mattered for an application providing no endpoint at all.
        //
        // An application wants exactly that: the connection process runs while the rest of it initializes. A
        // command-line program does not. Most of its commands never reach the server — a help screen, a catalogue, a
        // look at what is cached — and connecting on their behalf dials whatever host the configuration happens to
        // default to and prints a "Connection refused" the command never asked for.
        //
        // So for a CLI the endpoints are kept aside instead, and registerDeferredEndpoints() puts them in place when a
        // command turns out to need the server. Nothing is skipped: the state once connected is the same, reached at
        // the job's boot level rather than this one, which for a one-shot process is a few dozen milliseconds later and
        // after the command has worked out which server it was asked about.
        if (deferred) {
            deferredEndpoints = endpoints;
            return;
        }
        registerEndpoints(endpoints);
        BusService.bus(); // Instantiating the bus (if not already done) is enough to open the connection
    }

    /**
     * Registers the endpoints that {@link #bootModule()} kept aside for a command-line program, and so opens the bus.
     * Call it before the first bus call of a command that needs the server; it does nothing in an application, or on a
     * second call.
     *
     * <p>It logs nothing, unlike the boot: the boot log already listed the endpoints when it set them aside, and by the
     * time this runs the boot's log buffer has been flushed, so anything written here would print whether or not the
     * boot was asked to be verbose.
     */
    public static void registerDeferredEndpoints() {
        List<BusCallEndpoint> endpoints = deferredEndpoints;
        if (endpoints == null) // an application, or already registered
            return;
        deferredEndpoints = null; // before registering, so that a re-entrant call cannot register them twice
        registerEndpoints(endpoints);
    }

    private static void registerEndpoints(List<BusCallEndpoint> endpoints) {
        List<String> registered = new java.util.ArrayList<>(endpoints.size());
        for (BusCallEndpoint<?, ?> endpoint : endpoints) {
            BusCallService.registerBusCallEndpoint(endpoint);
            // AFTER the registration, so an endpoint whose registration throws is not reported as registered.
            registered.add(toText(endpoint));
        }
        registeredEndpoints = java.util.Collections.unmodifiableList(registered);
    }

    private static String toText(BusCallEndpoint endpoint) {
        String functionClassName = endpoint.toAsyncFunction().getClass().getName();
        int p = functionClassName.indexOf('$');
        if (p > 0)
            functionClassName = functionClassName.substring(0, p);
        return endpoint.getAddress() + " -> " + functionClassName;
    }
}
