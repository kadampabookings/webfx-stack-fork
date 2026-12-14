package dev.webfx.stack.com.bus.spi.impl.json.server;

import dev.webfx.platform.ast.AST;
import dev.webfx.platform.ast.AstObject;
import dev.webfx.platform.ast.json.Json;
import dev.webfx.platform.async.Future;
import dev.webfx.platform.console.Console;
import dev.webfx.stack.com.bus.Bus;
import dev.webfx.stack.com.bus.DeliveryOptions;
import dev.webfx.stack.com.bus.spi.impl.json.JsonBusConstants;
import dev.webfx.stack.session.Session;
import dev.webfx.stack.session.isolation.IsolatedSession;
import dev.webfx.stack.session.state.SessionAccessor;
import dev.webfx.stack.session.state.StateAccessor;
import dev.webfx.stack.session.state.server.ServerSideStateSessionSyncer;



/**
 * @author Bruno Salmon
 */
public final class ServerJsonBusStateManager implements JsonBusConstants {

    private final static boolean LOG_RAW_MESSAGES = false;

    // One line per server run, not one per frame: the shape that triggers it is chosen by the caller.
    private static boolean unstampableStateReported;

    public static void initialiseStateManagement(Bus serverJsonBus) {
        // We register at PING_STATE_ADDRESS a handler that just replies to the client who sent that ping state with an
        // empty body. What's important here is not the body, but the triggering of the state mechanism that will
        // consider
        serverJsonBus.register(JsonBusConstants.PING_STATE_ADDRESS, message -> message.reply(null, new DeliveryOptions()));
    }

    public static Future<IsolatedSession> manageStateOnIncomingOrOutgoingRawJsonMessage(AstObject rawJsonMessage, IsolatedSession serverSession, boolean incoming) {
        return manageStateOnIncomingOrOutgoingRawJsonMessage(rawJsonMessage, serverSession, incoming, null);
    }

    /**
     * @param clientAddress for an incoming message, the caller's network address as the transport read it (null
     *                      when it could not); stamped on the state in place of whatever the client sent
     */
    public static Future<IsolatedSession> manageStateOnIncomingOrOutgoingRawJsonMessage(AstObject rawJsonMessage, IsolatedSession serverSession, boolean incoming, String clientAddress) {
        AstObject headers = rawJsonMessage.getObject(JsonBusConstants.HEADERS);
        Object originalState = headers == null ? null : StateAccessor.decodeState(headers.getString(JsonBusConstants.HEADERS_STATE));

        // Incoming message (from client to server)
        if (incoming) {
            if (LOG_RAW_MESSAGES)
                Console.log(">> Incoming message : " + Json.formatNode(rawJsonMessage));
            // Mark it as having come from outside. The mirror of the serverOrigin stamp below, and
            // deliberately NOT its complement: both are positive assertions, and neither should ever be
            // derived from the absence of the other — see the note on setOutgoingJsonRawMessageState.
            // This is the ONLY place a client message can enter, so
            // it is the only place that can say so with authority — and it overwrites rather than
            // defaults, so a caller who sends clientOrigin:false is corrected rather than believed. The
            // asymmetry is the whole value: server-internal work never passes through the bridge and so
            // never carries the stamp, which is what lets a rule distinguish "a client asked for this"
            // from "the server did it", something no endpoint downstream can tell for itself.
            //
            // Stamped BEFORE the session sync so everything past this point, including the sync's own
            // decisions, sees it. A message that arrived with no state at all gets one created here: the
            // absence of a state header must not be a way to arrive unstamped.
            // A state this method cannot WRITE to is a state it cannot stamp, and the stamp is the whole
            // point of the paragraph above. decodeState hands back the header's RAW STRING when it does not
            // parse as a JSON object, and setStateAttribute does nothing at all to a String — so both stamps
            // below would silently fail to land, and the message would travel on bearing no origin, which
            // every reader of isClientOrigin() reads as "the server did this". MEASURED against the built
            // server rather than reasoned about: state headers of x, [], 123 and "x" each decode to a String,
            // and each still reports isClientOrigin() == false after being stamped.
            //
            // Discarded rather than carried, because such a state tells the server nothing to begin with:
            // every attribute read on it returns null, so there is nothing in it to preserve. Nothing
            // legitimate sends one — a client builds its state with createEmptyState — and a message that
            // arrives with no state at all is already handled, on the very next line, by creating one.
            originalState = discardIfUnstampable(originalState);
            originalState = StateAccessor.setClientOrigin(originalState, true);
            // The caller's address, under the same rule: overwritten, null included, so a client cannot name its own.
            StateAccessor.setClientAddress(originalState, clientAddress);
            // We sync the application serverSession with the incoming state. This is at this point that the serverSession
            // switch can happen if requested by the client, in which case a different serverSession will be returned.
            return ServerSideStateSessionSyncer.syncIncomingState(serverSession, originalState)
                    .compose(pair -> {
                        // Getting the final session and incoming state as a result
                        IsolatedSession finalServerSession = pair.get1();
                        Object finalIncomingState = pair.get2();
                        // We memorize that final state in the raw message
                        setJsonRawMessageState(rawJsonMessage, headers, finalIncomingState);
                        // We tell the client is live
                        clientIsLive(finalIncomingState, finalServerSession, false);
                        // We tell the message delivery can now continue into the server and return the serverSession (not
                        // sure if the serverSession object will be useful - the most important thing is to complete this
                        // asynchronous operation so the delivery can go on)
                        return Future.succeededFuture(finalServerSession);
                    });
        }

        // Outgoing message (from server to client)
        // We enrich the state with possible further info coming from the serverSession (ex: serverSessionId change)
        Object finalOutgoingState = ServerSideStateSessionSyncer.syncOutgoingState(originalState, serverSession);
        // We pass that final state inside the raw message
        setOutgoingJsonRawMessageState(rawJsonMessage, headers, finalOutgoingState);
        if (LOG_RAW_MESSAGES)
            Console.log("<< Outgoing message : " + Json.formatNode(rawJsonMessage));
        // We tell the message delivery can now continue into the client and return the serverSession (not sure if the serverSession
        // object is useful - the most important thing is to complete this asynchronous operation so the delivery can go on)
        return Future.succeededFuture(serverSession);
    }

    /**
     * The incoming state, or null when it is one this class could not stamp — in which case the caller
     * creates a fresh one, as it already does for a message that arrives with no state at all.
     *
     * <p>Public so that a check can exercise it without standing up a session; the rule it carries is part of
     * what this class promises, not a test hook.
     */
    public static Object discardIfUnstampable(Object decodedState) {
        if (decodedState == null || decodedState instanceof AstObject)
            return decodedState;
        if (!unstampableStateReported) {
            unstampableStateReported = true;
            Console.log("🛡 Discarded an incoming state the bridge could not stamp, and created a fresh one in"
                        + " its place. Reported once per server run.");
        }
        return null;
    }

    public static void setJsonRawMessageState(AstObject rawJsonMessage, AstObject headers, Object state) {
        if (state != null) {
            if (headers == null)
                rawJsonMessage.set(JsonBusConstants.HEADERS, headers = AST.createObject());
            headers.set(JsonBusConstants.HEADERS_STATE, StateAccessor.encodeState(state));
        }
    }

    // Use this when writing a state that is leaving the server toward a client. It stamps the
    // serverOrigin marker so the recipient distinguishes authoritative server pushes from
    // peer-to-peer broadcast headers leaked by a publisher.
    //
    // NOT the complement of clientOrigin, and deliberately not derived from it. Both are POSITIVE
    // assertions, which is what makes each safe: a reader trusts only what is affirmed, so a message
    // carrying neither marker is refused by both rules. Rewriting either as the other's negation would
    // turn "trust what is affirmed" into "trust what is not denied", and absence is the default state
    // of the world — the failure mode would move from someone having to lie to someone having to
    // forget, and forgetting is far commoner. They are also stamped by different components that know
    // different things, and read by parties with different powers to verify. The symmetry is real; the
    // equivalence is not.
    public static void setOutgoingJsonRawMessageState(AstObject rawJsonMessage, AstObject headers, Object state) {
        if (state != null)
            StateAccessor.setServerOrigin(state, true);
        setJsonRawMessageState(rawJsonMessage, headers, state);
    }

    /**
     * Notified when a client is confirmed live, carrying its runId plus the session facts the push
     * layer records for the /monitor page (current userId, build version, PWA mode, device profile,
     * BO/FO app) — without this module depending on it. {@code userId} reflects the session's CURRENT
     * login, re-read each tick. {@code sessionFamilyId} is not a monitor fact at all but the address a
     * revoked session is reached at: it lets the push layer tell exactly the clients of a revoked family
     * that they are over, instead of leaving each to find out at its next message. It is re-read each
     * tick too, but it does NOT follow a logout the way the userId does — the syncer only ever records a
     * family it verified, so a logged-out session goes on naming its last one.
     *
     * <p>{@code ownerSessionId} is what makes that address safe to act on. The runId above is CHOSEN BY THE
     * CLIENT — it arrives in the message state and nothing authenticates it — while the family beside it
     * comes from a token this server verified. Handed over as a bare pair, the two would let a caller file
     * its own (perfectly genuine) family under somebody else's runId, and then sign that person out simply
     * by ending its own session. So the session that first claims a runId owns it, and a later claim from a
     * different session is refused rather than believed.
     */
    @FunctionalInterface
    public interface ClientLiveListener {
        void onClientLive(Object runId, Object userId, String clientVersion, Boolean pwa, String clientProfile, Boolean backoffice, String sessionFamilyId, String ownerSessionId);
    }

    private static ClientLiveListener clientLiveListener;

    public static void setClientLiveListener(ClientLiveListener clientLiveListener) {
        ServerJsonBusStateManager.clientLiveListener = clientLiveListener;
    }

    public static boolean clientIsLive(Object state, Session session, boolean ping) {
        if (clientLiveListener != null) {
            // Trying to get the client runId from the state
            String runId = StateAccessor.getRunId(state);
            if (runId == null) {
                // If not found, trying to get it from the session
                runId = SessionAccessor.getRunId(session);
            }
            if (runId != null) {
                // Read the invariant client facts from the session (the client sent them once at
                // connection). Re-supplied on every live tick so a push entry created after connect
                // still picks them up.
                clientLiveListener.onClientLive(runId, SessionAccessor.getUserId(session), SessionAccessor.getClientVersion(session), SessionAccessor.getPwa(session), SessionAccessor.getClientProfile(session), SessionAccessor.isBackoffice(session), SessionAccessor.getSessionFamilyId(session), session.id());
                return true; // to tell that we found the runId
            }
            Console.warn("ServerJsonBusStateManager.clientIsLive() was called but no runId could be found (session id = " + session.id() + ", ping = " + ping + ")");
        }
        return false;
    }

}
