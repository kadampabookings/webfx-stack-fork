package dev.webfx.stack.db.query.cli;

import dev.webfx.platform.async.Future;
import dev.webfx.stack.authn.AuthenticateWithUsernamePasswordCredentials;
import dev.webfx.stack.authn.AuthenticateWithVerificationCodeCredentials;
import dev.webfx.stack.authn.SendMagicLinkCredentials;
import dev.webfx.stack.authn.AuthenticationService;
import dev.webfx.stack.authn.buscall.AuthenticationServiceBusAddress;
import dev.webfx.stack.com.bus.DeliveryOptions;
import dev.webfx.stack.com.bus.call.BusCallService;
import dev.webfx.stack.session.state.StateAccessor;
import dev.webfx.stack.session.state.client.ClientSideStateSession;

/**
 * The caller a run probes as: signed in with a password the operator typed, or restored from the cache, and in
 * both cases only usable once the audience it actually got has been confirmed.
 *
 * <h3>Why the login goes through {@code BusCallService} and the probes do not</h3>
 *
 * <p>{@code AuthenticationService.authenticate} sends the same bus call this does, to the same address — it
 * simply does not let a caller attach a state to the message, and the state is where the {@code backoffice}
 * flag rides. That flag is what the server reads at login to decide the audience it signs into the token, and
 * a CLI's flag cannot come from the usual place: {@code ClientSideStateSession} reads it once, statically, from
 * {@code Meta.getBackoffice()}, which is derived from the executable module's NAME. One executable therefore
 * has one audience for its whole life, and {@code --audience} would be a lie.
 *
 * <p>So the login — and only the login — is sent with explicit delivery options. The outgoing syncer sets the
 * flag with {@code override=false}, so a value already present is left alone: ours wins by being there first,
 * rather than by racing. Everything after the login is unaffected, because from then on the audience comes
 * from the VERIFIED token and no claim can move it.
 *
 * <p>The probes themselves go through {@code QueryService.executeQuery}, untouched — see {@link ClientPath} for
 * why that matters and what would happen if they did not.
 *
 * <h3>The confirmation, which is not optional</h3>
 *
 * <p>Asking for an audience is not getting one. {@link #confirmAudience} reads the audience back off the token
 * the server minted and refuses the run when it is not the one requested or cannot be read at all. A run that
 * skipped this would test one arm and report the other, which is the failure this tool was commissioned
 * after.
 *
 * @author Claude Code
 */
public final class CallerSession {

    private final String username;
    private final Audience requestedAudience;
    /**
     * The token this session was RESTORED from, or null when it was minted in this run.
     *
     * <p>Kept because {@link #token()} reads the live client state, and between restoring a token and
     * asking what it is there is a round trip to the server. A run that found nothing there refused with
     * "the token does not say which audience it was minted for" — a sentence about the server, produced by
     * a client that was holding nothing to read. The cached token has just been verified by that same
     * round trip, so falling back to it answers from the thing the run is actually presenting.
     */
    private final String restoredToken;

    /**
     * The challenge the password step came back with instead of a session, or null when it signed in.
     *
     * <p>A password login that owes a second factor mints NOTHING: the server holds the proven login
     * against this run's id and answers with the marker, so there is no token to read and the audience
     * confirmation would refuse the run with "the token does not say which audience it was minted for" — a
     * sentence about a server that did exactly what it should. Keeping the reply is what lets a front end
     * tell "this account owes a factor" from "this login failed", which are the two things that sentence
     * used to be said about.
     */
    private final SecondFactorChallenge secondFactorChallenge;

    private CallerSession(String username, Audience requestedAudience) {
        this(username, requestedAudience, null, null);
    }

    private CallerSession(String username, Audience requestedAudience, String restoredToken) {
        this(username, requestedAudience, restoredToken, null);
    }

    private CallerSession(String username, Audience requestedAudience, String restoredToken,
                          SecondFactorChallenge secondFactorChallenge) {
        this.restoredToken = restoredToken;
        this.username = username;
        this.requestedAudience = requestedAudience;
        this.secondFactorChallenge = secondFactorChallenge;
    }

    public String username() {
        return username;
    }

    public Audience requestedAudience() {
        return requestedAudience;
    }

    /** The token the server minted for this session, or null before one has arrived. Never printed. */
    public String token() {
        String live = ClientSideStateSession.getInstance().getUserToken();
        return live != null ? live : restoredToken;
    }

    /**
     * The second factor this login still owes, or null when it owes none.
     *
     * <p>Non-null means NOTHING WAS MINTED: there is no token, {@link #confirmAudience()} will refuse, and
     * the login is finished by sending the factor's own credentials on this same run — the held entry is
     * keyed by the run id, so it must be the same process and the same connection that answers. Those
     * credentials are the application's types, not this module's; {@link #callWithAudience} is how they are
     * sent.
     */
    public SecondFactorChallenge secondFactorChallenge() {
        return secondFactorChallenge;
    }

    /** The caller the client session believes it is — a principal object, whose {@code toString} is safe. */
    public Object userId() {
        return ClientSideStateSession.getInstance().getUserId();
    }

    /**
     * Signs in with a password, asking for {@code audience}.
     *
     * <p>The password is taken as a {@code char[]} and cleared by the caller: a {@code String} would sit in the
     * heap until a garbage collection that may not come before a crash dump does. It is wrapped in the
     * credentials record for exactly as long as the call takes.
     *
     * <h3>A right password does not always sign anybody in</h3>
     *
     * <p>Under a back-office second-factor policy, an account holding a confirmed factor gets the pending
     * marker instead of a session: the password was right, the login is held server-side against this run's
     * id, and nothing was minted or pushed. That reply used to be dropped on the floor here, so the run went
     * on to confirm an audience on a token that did not exist and refused with a sentence about the server.
     * It is now read into the returned session ({@link #secondFactorChallenge()}), where a front end that can
     * answer a factor finds it and one that cannot has something true to say.
     */
    public static CallerSession signIn(String username, char[] password, Audience audience, long timeoutMillis) {
        Object state = outgoingState(audience);
        DeliveryOptions options = new DeliveryOptions().setState(state);
        Future<Object> call = BusCallService.call(
            AuthenticationServiceBusAddress.AUTHENTICATE_METHOD_ADDRESS,
            new AuthenticateWithUsernamePasswordCredentials(username, new String(password)),
            options);
        Object reply = ClientRuntime.await(call, timeoutMillis, "Signing in as " + username);
        // Parsed, never trusted: null means "this reply is not a challenge", which is every ordinary login.
        return new CallerSession(username, audience, null, SecondFactorChallenge.parse(reply));
    }

    /**
     * Presents a cached token and asks the server whether it still stands.
     *
     * <p>The verification round trip is the whole point: a cached token can be past its access window, revoked,
     * or minted by a server that has since rotated its signing key, and all three come back as "no identity"
     * rather than as an error on the probe. Finding out here means the operator is told to sign in again,
     * instead of a probe reporting zero rows and a rehearsal recording it.
     */
    /**
     * Asks the server to send this address a verification code, for a sign-in with no password.
     *
     * <h3>Why a code and not a link</h3>
     *
     * <p>{@code verificationCodeOnly} is passed true, and the flag exists for exactly this case: its own
     * comment says it prevents "losing the application context (code entered within the same page)". A
     * terminal has no page to come back to, so a clickable link would open a browser that signs ITSELF in and
     * leaves this process where it was. A code can be carried to where the session is wanted.
     *
     * <h3>What the server does with it, and what it will not do</h3>
     *
     * <p>The mailbox is not a second factor. For an account that must present one in the back office, a
     * redemption opens a RECOVERY-ONLY session — the back-office tier with the FRONT-OFFICE audience — which
     * every back-office guard refuses. That is deliberate upstream, and this tool needs no special handling
     * for it: {@link #confirmAudience()} reads the arm back off the token and refuses a run that asked for
     * {@code back-office}, rather than probing with a session that cannot answer back-office questions.
     *
     * <p>So this is a password-free sign-in for accounts with no factor requirement, and an honest refusal
     * for the rest. It is not a way around a second factor, and must not be made into one.
     */
    public static void sendVerificationCode(String email, ServerEndpoint endpoint, Audience audience,
                                            long timeoutMillis) {
        Object state = outgoingState(audience);
        DeliveryOptions options = new DeliveryOptions().setState(state);
        Future<Object> call = BusCallService.call(
            AuthenticationServiceBusAddress.AUTHENTICATE_METHOD_ADDRESS,
            // requestedPath "/" and a null language and context: the first is where a link would land and is
            // moot for a code, and the last two let the server pick its own default mailbox and template. A
            // context is Modality's own type, which this module deliberately does not know.
            new SendMagicLinkCredentials(email, endpoint.httpOrigin(), "/", null, true, null),
            options);
        ClientRuntime.await(call, timeoutMillis, "Requesting a verification code for " + email);
    }

    /**
     * Signs in by redeeming a verification code, which carries no username: the code identifies the pending
     * link server-side, so {@code username} here is only what this run records about itself.
     *
     * <p>The code is a credential that mints a session, so it is handled exactly as the password is — read
     * from a terminal into a {@code char[]} the caller clears, never taken from the command line where a
     * shell would keep it. The {@code String} the protocol requires is the same unavoidable window the
     * password has, and no wider.
     */
    public static CallerSession signInWithVerificationCode(String username, char[] verificationCode,
                                                           Audience audience, long timeoutMillis) {
        Object state = outgoingState(audience);
        DeliveryOptions options = new DeliveryOptions().setState(state);
        Future<Object> call = BusCallService.call(
            AuthenticationServiceBusAddress.AUTHENTICATE_METHOD_ADDRESS,
            new AuthenticateWithVerificationCodeCredentials(new String(verificationCode)),
            options);
        ClientRuntime.await(call, timeoutMillis, "Redeeming a verification code as " + username);
        return new CallerSession(username, audience);
    }

    /**
     * Sends any credentials object to the authenticate endpoint carrying this run's audience, and answers
     * with whatever the server replied.
     *
     * <p>Exists because the credentials of an application's own flows are the APPLICATION's types, not this
     * module's — a device login is Modality's, as a magic-link context is. This module supplies the one
     * thing a caller cannot assemble from outside the package: the outgoing state that carries the
     * requested audience, without which the server decides the arm from the executable's name.
     *
     * <p>It does NOT mint anything by itself and must not be mistaken for a login. A flow whose session
     * arrives later, by push, uses {@link #awaitPushedSession} for the second half.
     *
     * @param what what to say if it fails or times out — never the credentials, which may hold a secret
     */
    public static Object callWithAudience(Object credentials, Audience audience, long timeoutMillis,
                                          String what) {
        DeliveryOptions options = new DeliveryOptions().setState(outgoingState(audience));
        Future<Object> call = BusCallService.call(
            AuthenticationServiceBusAddress.AUTHENTICATE_METHOD_ADDRESS, credentials, options);
        return ClientRuntime.await(call, timeoutMillis, what);
    }

    /**
     * Waits for a session this run did not ask for twice: one somebody else approves, which then arrives on
     * this connection by push.
     *
     * <h3>Watching a local field is not the polling the design removed</h3>
     *
     * <p>RFC 8628 has a client ask the server, again and again, whether anybody has approved yet. Nothing
     * here asks the server anything: the session is pushed to this run's own address, {@code
     * ClientSideStateSession} applies it on the bus thread, and this loop watches the field it sets. No
     * request leaves the machine while it waits, so there is no {@code authorization_pending}, no {@code
     * slow_down}, and no interval to tune — the two have the same shape and nothing else in common.
     *
     * <p>Returns null when nothing arrived before {@code waitMillis}. That is the ordinary ending for a
     * request nobody approved, so it is a value rather than an exception: the caller has something to print
     * and no stack trace to read.
     *
     * @param username what this run records about itself; the server has already decided whose session it is
     */
    /**
     * The token this run holds right now, or null — captured by a caller that is about to ask for a
     * session, so it can tell a new one from the one it already had.
     *
     * <p>Exists because WHEN that is captured decides whether a fast push is seen at all. See the overload
     * below.
     */
    /**
     * Forgets any session this process inherited, so a run that means to be nobody IS nobody.
     *
     * <h3>Why a run could inherit one at all</h3>
     *
     * <p>There are TWO session stores and only one of them was being declined. This tool's own cache, in
     * the configuration directory at mode 600, is not opened by an anonymous run — that much was true, and
     * the comment saying so was written as if it settled the matter. It did not. The WebFX client keeps a
     * SECOND copy: {@code LocalStorageSessionStore} serialises every session attribute, {@code userToken}
     * included, into {@code ~/.webfx/apps/<app>/internalStorage/localStorage.properties}, and
     * {@code ClientSideStateSession} reloads it in its own constructor — before any command's code runs,
     * through a store this tool never mentions.
     *
     * <p>So an anonymous probe on a machine where somebody had signed in answered AS THAT CALLER:
     * {@code persons-without-session} returned 3,670, one organisation's scoped Person count, printed
     * under a line reading "caller anonymous". The numbers were real; the identity in the heading was not.
     *
     * <h3>Local only — this is not a logout</h3>
     *
     * <p>The token and the user id are cleared in THIS process and nothing is sent. Announcing a logout
     * would be the obvious way to be sure, and it would end the session a person left cached on their own
     * machine because a measurement wanted to be anonymous for a second. A tool that takes readings must
     * not sign its operator out to take one.
     *
     * <p>It does not undo the persistence, which is the other half of the same finding and needs the store
     * replaced rather than emptied: a token at rest in a world-readable file is still that, whoever reads
     * it next.
     */
    public static void forgetInheritedSession() {
        ClientSideStateSession session = ClientSideStateSession.getInstance();
        session.changeUserToken(null, false);
        session.changeUserId(null, false, false);
    }

    public static String currentToken() {
        return ClientSideStateSession.getInstance().getUserToken();
    }

    /**
     * Waits for a session that arrives by push, treating anything different from {@code tokenBefore} as it.
     *
     * <p><b>The caller captures the "before", and that is the whole point of this overload.</b> The
     * three-argument version captures it when the wait STARTS, which is correct only while the push is
     * slower than the code between the request and the wait. A browser-approved device login is minutes
     * slow, so it never noticed. A guest login is not: the gateway validates the cart link and pushes
     * within the same call, so the session can land BEFORE the wait begins — and then "before" is already
     * the new token, nothing ever differs from it, and the run reports that no session arrived while
     * holding one. Which is exactly how it read.
     *
     * <p>So a caller that may be pushed to quickly takes {@link #currentToken()} before it asks, and hands
     * it here. A token that is already different on the first look is returned immediately rather than
     * waited out.
     */
    public static CallerSession awaitPushedSession(String username, Audience audience, long waitMillis,
                                                   String tokenBefore) {
        long deadline = System.currentTimeMillis() + waitMillis;
        while (System.currentTimeMillis() < deadline) {
            String token = ClientSideStateSession.getInstance().getUserToken();
            if (token != null && !token.equals(tokenBefore))
                return new CallerSession(username, audience);
            try {
                Thread.sleep(POLL_INTERVAL_MILLIS);
            } catch (InterruptedException e) {
                // Somebody pressed Ctrl-C. Restore the flag and stop waiting rather than swallowing it:
                // a wait that ignores an interrupt is a wait that cannot be ended.
                Thread.currentThread().interrupt();
                return null;
            }
        }
        return null;
    }

    /**
     * Waits for a pushed session, capturing the "before" token itself.
     *
     * <p>Safe only where the push cannot beat the code between asking and waiting — a device login, where
     * a person reads a code first. Anything pushed within the answering call must use the overload above
     * and capture the token before it asks.
     */
    public static CallerSession awaitPushedSession(String username, Audience audience, long waitMillis) {
        return awaitPushedSession(username, audience, waitMillis, currentToken());
    }

    /** How often the local field is looked at. Nothing leaves the machine, so this is not a request rate. */
    private static final long POLL_INTERVAL_MILLIS = 250;

    /**
     * The state every call of this tool carries: which arm it is asking for, and what kind of client is asking.
     *
     * <h3>Why the profile is here at all</h3>
     *
     * <p>The server records a {@code clientProfile} per connected run — the back office's {@code /monitor} page
     * breaks its connected clients down by it, and {@code ListLiveSessions} shows a super administrator who is
     * signed in. A browser sends {@code browser|os|deviceType} ("Chrome|Windows|phone"); every Java client sends
     * NOTHING, because the string is built from {@code navigator}. So a command-line session arrived as a blank,
     * indistinguishable from any other client that does not report.
     *
     * <p>Its user agent is no better: {@code JreClientUserAgentProvider} reports
     * {@code System.getProperty("java.runtime.name")} — "OpenJDK Runtime Environment", true of this tool and of
     * every other JVM client alike. Changing THAT would change what every WebFX JRE application reports, which is
     * not this module's business; the profile is the client's own to state.
     *
     * <h3>What it is, and what it is not</h3>
     *
     * <p>Same shape as the browser's, so the existing breakdowns keep working: the client, the operating system,
     * and a device type taken from the four the page already knows rather than a fifth invented here — a terminal
     * runs on a machine, and "desktop" is the honest one of those four.
     *
     * <p><b>It is a claim, not a fact.</b> Any client can send any string, and nothing on the server checks this
     * one. It is for telling an operator's own sessions apart on a monitoring page, never for a decision — see
     * the device-login design note, which keeps observed and claimed apart for exactly this reason.
     */
    static Object outgoingState(Audience audience) {
        Object state = StateAccessor.setBackoffice(StateAccessor.createEmptyState(), audience.backofficeFlag());
        return StateAccessor.setClientProfile(state, clientProfile());
    }

    /** {@code <client>|<os>|desktop} — see {@link #outgoingState}. */
    static String clientProfile() {
        String os = System.getProperty("os.name");
        return clientName + "|" + (os == null || os.isBlank() ? "unknown" : os) + "|desktop";
    }

    private static String clientName = "CLI";

    /**
     * Names the program for the monitoring pages, for an application built on this module to call once at boot.
     *
     * <p>Defaulted rather than required, and defaulted to something generic: this module is WebFX's, so it cannot
     * know it is running inside KBS. Unset, a session still reports "CLI" and is still told apart from a browser,
     * which is the whole point.
     */
    public static void setClientName(String name) {
        if (name != null && !name.isBlank())
            clientName = name.trim();
    }

    private static volatile java.util.function.Function<SessionCache.Entry, String> presentationGuard;

    /**
     * Lets the program built on this module refuse to present a cached session, for it to call once at boot.
     *
     * <p>{@link #restore} is the one place a cached token is put on the wire, so a rule asked here is asked
     * of every command, runner and sweep, including the ones that load their slots themselves. The guard
     * answers why the session may not be presented, or null when it may. Unset, nothing is refused: the
     * rule is the program's, because only the program knows whether somebody is sitting at it.
     */
    public static void setPresentationGuard(java.util.function.Function<SessionCache.Entry, String> guard) {
        presentationGuard = guard;
    }

    /**
     * The cached session, presented only to end it. Never refused by the guard: signing a session out
     * takes access away, and a rule about who may USE a session has no reason to keep one alive.
     */
    public static CallerSession restoreToSignOut(SessionCache.Entry entry, long timeoutMillis) {
        return restoreUnguarded(entry, timeoutMillis);
    }

    public static CallerSession restore(SessionCache.Entry entry, long timeoutMillis) {
        java.util.function.Function<SessionCache.Entry, String> guard = presentationGuard;
        String problem = guard == null ? null : guard.apply(entry);
        if (problem != null)
            throw new IllegalStateException(problem);
        return restoreUnguarded(entry, timeoutMillis);
    }

    private static CallerSession restoreUnguarded(SessionCache.Entry entry, long timeoutMillis) {
        ClientSideStateSession.getInstance().changeUserToken(entry.token(), false);
        ClientRuntime.await(AuthenticationService.verifyAuthenticated(), timeoutMillis,
                            "Checking the cached session for " + entry.username());
        return new CallerSession(entry.username(), entry.audience(), entry.token());
    }

    /**
     * Why this session is not the audience that was asked for, or null when it is.
     *
     * <p>Call it after signing in or restoring, and before any probe.
     */
    public String confirmAudience() {
        return TokenAudience.refusal(token(), requestedAudience);
    }

    /** The audience the server actually minted, or null when the token does not say. */
    public Audience actualAudience() {
        return TokenAudience.of(token());
    }

    /** Ends this session server-side. The cache is the caller's to clear; this is the half the server sees. */
    public void signOut(long timeoutMillis) {
        ClientRuntime.await(AuthenticationService.logout(), timeoutMillis, "Signing out");
    }
}
