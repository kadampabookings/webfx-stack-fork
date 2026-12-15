package dev.webfx.stack.db.query.cli;

/**
 * Turning a freshly authenticated session into something a front end may cache — and refusing when it is
 * not the arm that was asked for.
 *
 * <h3>Why this is one method and not a convention</h3>
 *
 * <p>Every way into this tool ends the same way: a session arrives, the arm it actually carries is read
 * back off the server's own token signature, and only then is it written to the cache. {@link #accept} is
 * that ending, once, for all of them.
 *
 * <p><b>A session of the wrong arm is signed out server-side and never cached.</b> That is the whole
 * point. A cached one would be presented by the next run, which would then test the arm this one refused —
 * and the answer would look exactly like a correct answer, because it is a real session with real rows.
 * The window needed the same ending as the terminal, and three flows each remembering to do it is three
 * chances to forget; the one that forgot would be the quiet one.
 *
 * <h3>What it deliberately does not do</h3>
 *
 * <p>It does not build the credentials. Those are Modality's types, and this module sits below Modality —
 * so each front end composes its own request and hands the resulting session here. That is a few lines
 * duplicated, and they are the lines where nothing can go quietly wrong: a mistake there fails to sign in
 * at all.
 *
 * @author Claude Code
 */
public final class SignIn {

    private SignIn() {
    }

    /**
     * Sends a verification code to a mailbox, for the sign-in that will redeem it.
     *
     * <p><b>Requesting and redeeming must happen in one run, and the server requires it.</b> A code is
     * looked up by value AND by the login run that asked for it — the entry tab must be the request tab —
     * which is what stops two people sharing six digits in the same minute and what makes the attempt cap
     * mean anything. Asking in one process and redeeming in another gives two run ids and an honest
     * "magic link not found".
     */
    public static void sendVerificationCode(String username, ServerEndpoint endpoint, Audience audience,
                                            long timeoutMillis) {
        CallerSession.sendVerificationCode(username, endpoint, audience, timeoutMillis);
    }

    /**
     * Signs in with a password, or with a verification code, and gives back what may be cached.
     *
     * <p><b>For a front end that cannot answer a second factor.</b> When the password was right and the
     * account owes a factor, nothing was minted and this refuses with that as the reason — rather than with
     * the audience confirmation's "the token does not say which audience it was minted for", which is what a
     * missing token produces and which blames the server for doing the right thing. A front end that CAN
     * answer one signs in through {@link CallerSession#signIn}, reads
     * {@link CallerSession#secondFactorChallenge()}, sends the factor's own credentials on the same run, and
     * ends here at {@link #accept} like everything else.
     *
     * @param secret           the password or the code; the CALLER owns it and should clear it afterwards,
     *                         because only the caller knows when it is finished with
     * @param verificationCode whether {@code secret} is a mailed code rather than a password
     * @throws IllegalStateException when the account owes a second factor this front end cannot answer
     */
    public static SessionCache.Entry withPassword(String username, char[] secret, boolean verificationCode,
                                                  Audience audience, ServerEndpoint endpoint,
                                                  long timeoutMillis) {
        CallerSession session = verificationCode
            ? CallerSession.signInWithVerificationCode(username, secret, audience, timeoutMillis)
            : CallerSession.signIn(username, secret, audience, timeoutMillis);
        SecondFactorChallenge challenge = session.secondFactorChallenge();
        if (challenge != null)
            // Nothing to sign out: no session was minted. The held login expires on its own, in the minutes
            // the challenge named.
            throw new IllegalStateException(
                "The password was accepted, but this account must present a second factor (" + challenge.methodsText()
                + ") and this way in cannot answer one. Use one that can: both the terminal and the window"
                + " complete a login whose challenge offers a code.");
        return accept(session, username, audience, endpoint, timeoutMillis);
    }

    /**
     * The arm is confirmed, or the session is ended and nothing is cached.
     *
     * @param username what the cache should call this session — a real username, a device-login label, or
     *                 the guest caller's name; the server decides whose session it is, never this
     * @return an entry ready for {@link SessionCache#store}, never one of the wrong arm
     * @throws IllegalStateException when the server granted an arm other than the one asked for
     */
    public static SessionCache.Entry accept(CallerSession session, String username, Audience audience,
                                            ServerEndpoint endpoint, long timeoutMillis) {
        String audienceProblem = session.confirmAudience();
        if (audienceProblem != null) {
            session.signOut(timeoutMillis);
            throw new IllegalStateException(audienceProblem);
        }
        return new SessionCache.Entry(session.token(), username, audience, endpoint.describe(),
                                      System.currentTimeMillis());
    }

    /**
     * The two refusals the second-factor step answers with, as the server spells them
     * ({@code ModalityAuthenticationI18nKeys}). One means "try again", the other means "stop", and telling
     * them apart by their key is the only way: the sentences beside them are written for a person to read
     * and are translated, while the key is a wire constant the server's own comment calls fixed.
     *
     * <p><b>Here rather than in a front end because there are two of them now.</b> The terminal learned to
     * answer a code first and the window second, and a rule this easy to get subtly wrong — see below —
     * cannot live in two copies that drift. The credentials themselves still cannot live here, because they
     * are Modality's types and this module sits beneath Modality; each front end composes its own request
     * and asks these two questions of whatever the server says back.
     */
    public static final String SECOND_FACTOR_CODE_KEY = "AuthnSecondFactorCodeError";
    public static final String SECOND_FACTOR_ATTEMPTS_EXCEEDED_KEY = "AuthnSecondFactorAttemptsExceededError";

    /**
     * Whether a refusal means "that code was wrong, try another".
     *
     * <h3>CONTAINS, and the one line of this that has already cost a feature twice</h3>
     *
     * <p>The key arrives buried. The server fails with {@code "[AuthnSecondFactorCodeError] That code was
     * not accepted"}, the bus prepends {@code "Server error: "} to every failure it carries, and each client
     * wraps that again with what it was doing. An {@code equals} or a {@code startsWith} on the key would
     * therefore never fire — and it fails silently in the worst direction: every refusal falls through to
     * "a transport failure", so one mistyped digit ends the login instead of asking again.
     */
    public static boolean isWrongSecondFactorCode(String refusal) {
        return refusal != null && refusal.contains(SECOND_FACTOR_CODE_KEY);
    }

    /** Whether a refusal means the login is over and the password must be typed again. */
    public static boolean isSecondFactorAttemptsExhausted(String refusal) {
        return refusal != null && refusal.contains(SECOND_FACTOR_ATTEMPTS_EXCEEDED_KEY);
    }
}
