package dev.webfx.stack.db.query.cli;

import dev.webfx.platform.ast.AST;
import dev.webfx.platform.conf.Config;
import dev.webfx.platform.conf.ConfigLoader;
import dev.webfx.platform.service.SingleServiceProvider;
import dev.webfx.stack.com.bus.Bus;
import dev.webfx.stack.com.websocket.WebSocket;
import dev.webfx.stack.com.websocket.WebSocketListener;
import dev.webfx.stack.com.websocket.spi.WebSocketServiceProvider;
import dev.webfx.stack.push.ClientPushBusAddressesSharedByBothClientAndServer;
import dev.webfx.stack.session.state.client.ClientSideStateSession;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * That a session which outlives a server restart can still be signed into.
 *
 * <h3>The failure this exists for</h3>
 *
 * <p>Observed in the window against staging, 2026-12-07: the server was restarted, the bus reconnected and
 * said so ("✅ Bus open"), and every sign-in from then on was refused with <i>Server error: No handlers for
 * address busCallService/client/99283664-…</i> — the server reporting that it had minted a session and had
 * nowhere to hand it to. Only restarting the whole program cleared it.
 *
 * <p>The cause is one line of bookkeeping, and nothing about sign-in. A close empties the bus's REMOTE
 * handler map ({@code SimpleBus.clearHandlers}) and clears {@code NetworkBus.handlerCount}, so
 * {@code ReconnectBus}'s re-registration loop — which runs on every {@code handleOpened} — finds nothing to
 * re-send. The applications do not notice because {@code PushClientService}'s static initializer installs a
 * hook that re-registers the client's push address on each open. The CLI deliberately does not resolve that
 * module (see {@link ClientRuntime}), and registered once instead, which is right for a one-shot command and
 * wrong for the two front ends that hold ONE connection for a session: the window and the REPL.
 *
 * <h3>Why a fake socket rather than a server</h3>
 *
 * <p>What has to be observed is a frame on the wire — whether {@code {"type":"register", …}} is sent again
 * after a reconnection — and a run against a real server could observe it only by restarting that server.
 * The {@code WebSocketServiceProvider} SPI is four methods wide, so the whole of the transport is replaceable
 * here: everything above it is the real thing — the real {@code ReconnectBus} created by the real
 * configuration, the real {@code ClientRuntime.connect}, the real addresses from the constants both ends
 * share. The socket is the only fake, and the close it reports is the one a restarted server sends (1006).
 *
 * <p>No network is touched and no server is needed, which is also why this can run in the suite at all.
 *
 * @author Claude Code
 */
public final class PushReconnectCheck {

    /** Every socket the bus has asked for, in order, each keeping what was written to it. */
    private static final List<FakeSocket> SOCKETS = Collections.synchronizedList(new ArrayList<>());

    public static void main(String[] args) throws Exception {
        // BEFORE anything resolves the provider: SingleServiceProvider memoises the first answer, so a
        // registration made after the bus had been created would be ignored and this would quietly measure
        // a real socket dialling localhost.
        SingleServiceProvider.registerServiceProvider(WebSocketServiceProvider.class,
            (WebSocketServiceProvider) (url, options) -> {
                FakeSocket socket = new FakeSocket();
                SOCKETS.add(socket);
                return socket;
            });
        // The session store the tool installs at boot level 1, which persists nothing. Called here because
        // this check does not boot the application (its jobs initializer would run the CLI's own job), and
        // without it ClientSideStateSession would reach the default store, which writes every session
        // attribute — userToken included — to a file under ~/.webfx.
        new EphemeralSessionModuleBooter().bootModule();

        String runId = ClientSideStateSession.getInstance().getRunId();
        String clientAddress =
            ClientPushBusAddressesSharedByBothClientAndServer.computeClientBusCallServiceAddress(runId);

        section("The connection a sign-in would use");
        // The endpoint is read back from the configuration rather than named, so ClientRuntime's own
        // guard — which refuses when the two disagree — is satisfied by construction. What it resolves to
        // varies with the machine: the built-in localhost:80 where nothing answers for BUS_SERVER_HOST, the
        // developer's last server where the executable's resolver reads a cached session. Neither is
        // dialled, because the transport is the fake below; the socket count asserted next is what proves
        // that, and every assertion after it would fail against a real one.
        Config websocket = ConfigLoader.getRootConfig().childConfigAt("webfx.stack.com.client.websocket");
        ServerEndpoint endpoint = new ServerEndpoint(websocket.getString("serverHost"),
            Integer.parseInt(websocket.getString("serverPort")),
            Boolean.TRUE.equals(websocket.getBoolean("serverSSL")));
        ClientRuntime runtime = ClientRuntime.connect(endpoint, "push-reconnect-check", 10_000);
        check("the bus opened over exactly one socket: " + SOCKETS.size(), SOCKETS.size() == 1);
        check("and it registered the address the server pushes a session to: " + clientAddress,
              registrationsOf(socket(1), clientAddress) == 1);
        // The address is asked of the shared constants rather than spelled here, so a check cannot keep
        // passing over a client and a server that have stopped agreeing about the format.
        check("which is busCallService/client/<runId>, from the constants both ends share",
              clientAddress.equals("busCallService/client/" + runId));

        section("A server restart: the socket closes and the bus dials again by itself");
        socket(1).serverWentAway();
        long deadline = System.currentTimeMillis() + 15_000;
        while (SOCKETS.size() < 2 && System.currentTimeMillis() < deadline)
            Thread.sleep(50);
        check("the bus reconnected without being asked: " + SOCKETS.size() + " sockets", SOCKETS.size() >= 2);
        if (SOCKETS.size() < 2) {
            System.exit(report("PushReconnectCheck"));
            return;
        }
        Bus bus = runtime.bus();
        while (!bus.isOpen() && System.currentTimeMillis() < deadline)
            Thread.sleep(50);
        check("and it is open again, which is all the window could see", bus.isOpen());
        check("the run id did not change, so the server is still pushing to the same address: " + runId,
              runId.equals(ClientSideStateSession.getInstance().getRunId()));

        section("What the new connection tells the server — the whole bug");
        // Waiting on the frame rather than asserting straight away: handleOpened runs on the scheduler
        // thread, and a check that read the list a microsecond early would fail for the wrong reason.
        while (registrationsOf(socket(2), clientAddress) == 0 && System.currentTimeMillis() < deadline)
            Thread.sleep(50);
        check("the client registers its push address on the NEW socket, so a sign-in after a server restart"
              + " has somewhere to be delivered", registrationsOf(socket(2), clientAddress) == 1);
        // Without this, the earlier assertion would pass on a client that registered twice and so answered
        // every push twice -- the server takes the second reply for an unknown one.
        check("exactly once, not once per reconnection attempt: "
              + registrationsOf(socket(2), clientAddress) + " register frames",
              registrationsOf(socket(2), clientAddress) == 1);
        check("and it sent no unregister for it, which would withdraw what it had just registered",
              frames(socket(2), "\"type\":\"unregister\"", clientAddress) == 0);
        // The closest this check can come to the server's own answer, which it has no server to ask: the
        // frame the bridge honoured on the first connection and the frame it is sent on the second are the
        // same bytes, so the only thing that was ever different about the second one was that it was absent.
        check("the frame is the one the server honoured a moment ago, character for character",
              registerFrame(socket(2), clientAddress).equals(registerFrame(socket(1), clientAddress)));

        section("A command that connects again on the same open connection adds nothing");
        // The terminal reaches connectNow once per command, and nothing closes the bus in between while a
        // session is pinned -- so this is the ordinary path, not a contrived one. Two handlers at the client
        // address would answer every push twice, and the server takes the second reply for an unknown one.
        ClientRuntime second = ClientRuntime.connect(endpoint, "push-reconnect-check", 10_000);
        check("the same connection answered it", second.bus() == bus && bus.isOpen());
        check("still one handler at the client's own address: " + remoteHandlersAt(bus, clientAddress),
              remoteHandlersAt(bus, clientAddress) == 1);
        check("and no second register frame went out on the open socket",
              registrationsOf(socket(2), clientAddress) == 1);

        section("And the ping endpoint is not registered a second time");
        // It is a LOCAL registration, which a close does not clear, so this one must NOT be re-made: two
        // handlers at that address would answer the server's keep-alive twice.
        check("one handler at the ping address, after a connection and a reconnection: "
              + localHandlersAt(bus, ClientPushBusAddressesSharedByBothClientAndServer
                                        .PUSH_PING_CLIENT_LISTENER_SERVICE_ADDRESS),
              localHandlersAt(bus, ClientPushBusAddressesSharedByBothClientAndServer
                                       .PUSH_PING_CLIENT_LISTENER_SERVICE_ADDRESS) == 1);
        runtime.close();
        System.exit(report("PushReconnectCheck"));
    }

    private static FakeSocket socket(int oneBased) {
        return SOCKETS.get(oneBased - 1);
    }

    /** The one {@code register} frame for that address, or "" when the socket carries none. */
    private static String registerFrame(FakeSocket socket, String address) {
        for (String frame : new ArrayList<>(socket.written))
            if (frame.contains("\"type\":\"register\"") && frame.contains(address))
                return frame;
        return "";
    }

    /** How many {@code register} frames for that address were written to a socket. */
    private static int registrationsOf(FakeSocket socket, String address) {
        return frames(socket, "\"type\":\"register\"", address);
    }

    private static int frames(FakeSocket socket, String type, String address) {
        int count = 0;
        for (String frame : new ArrayList<>(socket.written))
            if (frame.contains(type) && frame.contains(address))
                count++;
        return count;
    }

    private static int localHandlersAt(Bus bus, String address) throws Exception {
        return handlersAt(bus, true, address);
    }

    private static int remoteHandlersAt(Bus bus, String address) throws Exception {
        return handlersAt(bus, false, address);
    }

    /**
     * How many handlers the bus itself holds at an address — asked of {@code SimpleBus}'s own maps, because
     * the point of the two assertions above is the difference between what a close clears and what it does
     * not, and a count this check kept for itself would only re-state what it had done.
     */
    @SuppressWarnings("rawtypes")
    private static int handlersAt(Bus bus, boolean local, String address) throws Exception {
        Class<?> simpleBus = Class.forName("dev.webfx.stack.com.bus.spi.impl.client.SimpleBus");
        Method getHandlerMap = simpleBus.getDeclaredMethod("getHandlerMap", boolean.class);
        getHandlerMap.setAccessible(true);
        Map<?, ?> map = (Map<?, ?>) getHandlerMap.invoke(bus, local);
        List handlers = (List) map.get(address);
        return handlers == null ? 0 : handlers.size();
    }

    /**
     * A socket that writes to a list instead of to a network, and can be told the server went away.
     *
     * <p>Opens the moment the bus sets its listener, which a real one does a round trip later. That makes the
     * connection synchronous and nothing here depends on the difference: {@code ClientRuntime.awaitOpen}
     * polls, and every assertion below it waits for the frame it is about.
     */
    private static final class FakeSocket implements WebSocket {

        private volatile State state = State.CONNECTING;
        private WebSocketListener listener;
        final List<String> written = Collections.synchronizedList(new ArrayList<>());

        @Override
        public State getReadyState() {
            return state;
        }

        @Override
        public void send(String data) {
            written.add(data);
        }

        @Override
        public void setListener(WebSocketListener listener) {
            this.listener = listener;
            state = State.OPEN;
            listener.onOpen();
        }

        @Override
        public void close() {
            // Only the first close speaks. ReconnectBus closes whatever it is holding before it dials again,
            // and a real socket that is already closed reports nothing a second time -- a fake that did would
            // put a second "bus closed" through the bus and clear what the new connection had just set up.
            if (state == State.CLOSED)
                return;
            state = State.CLOSED;
            if (listener != null)
                listener.onClose(AST.createObject().set("code", 1000).set("reason", "closed by this client"));
        }

        /** The close a restarted server sends: 1006, remote, with no reason given. */
        void serverWentAway() {
            state = State.CLOSED;
            listener.onClose(AST.createObject().set("code", 1006).set("reason", "").set("remote", true));
        }
    }
}
