package dev.webfx.stack.db.query.cli;

import dev.webfx.platform.ast.ReadOnlyAstArray;
import dev.webfx.platform.ast.ReadOnlyAstObject;
import dev.webfx.platform.ast.json.Json;

import java.util.ArrayList;
import java.util.List;

/**
 * What the server answers when a password was right and a second factor is still owed: which kinds of
 * factor this login may be completed with, how long it has, and how many tries are left. It is not a
 * session and it names nobody — nothing was minted, nothing was pushed, and this run is still signed out.
 *
 * <pre>{@code {"secondFactorRequired":true,"methods":["totp","pk"],"expiresInSeconds":300,"attemptsRemaining":5}}</pre>
 *
 * <h3>Why the methods matter rather than being decoration</h3>
 *
 * <p>The list is the factors THIS ACCOUNT holds, confirmed and approved — not the kinds the server can
 * verify. An account enrolled in a passkey and nothing else is held at the password step and asked for the
 * passkey, and its challenge says {@code ["pk"]} alone; answering it with a code is refused twice over,
 * once because the login advertised no {@code totp} and again because there is no TOTP row to check
 * against. So {@link #offersTotp()} is the question a terminal has to ask before it offers to type six
 * digits: without it this tool would prompt for a code that cannot be right, spend an attempt on it, and
 * report a wrong code to somebody who typed the only code they have.
 *
 * <h3>Why it is parsed rather than trusted</h3>
 *
 * <p>Same rule as {@link DeviceLoginTicket}, for the same reason: the reply is a JSON string off the wire,
 * and a half-understood one is worse on a terminal than a refused one. {@code secondFactorRequired} must be
 * literally true — it is the discriminator that tells this reply from every other string a credentials call
 * may answer with (the passkey ceremony options and the account-creation continuation are strings too) —
 * and every field is read and type-checked before any of them is believed. Anything else is {@code null},
 * which the caller reads as "this login was not held for a factor" and goes on to the ordinary ending.
 *
 * <p>Refusal is {@code null} rather than an exception, again as the ticket does: a sign-in that was NOT
 * held for a factor is the ordinary case, so "not one of these" cannot be an error.
 *
 * @param methods           the method codes this login may be completed with, in the server's order, as
 *                          {@code SecondFactorMethod} spells them ({@code totp}, {@code pk}); never null,
 *                          possibly empty
 * @param expiresInSeconds  how long the held login stands, as the server counted it when it answered
 * @param attemptsRemaining how many codes this login will still look at
 *
 * @author Claude Code
 */
public record SecondFactorChallenge(List<String> methods, long expiresInSeconds, int attemptsRemaining) {

    private static final String REQUIRED_KEY = "secondFactorRequired";
    private static final String METHODS_KEY = "methods";
    private static final String EXPIRES_KEY = "expiresInSeconds";
    private static final String ATTEMPTS_KEY = "attemptsRemaining";

    /** The authenticator-app code — what a terminal can answer. Spelled as the server spells it. */
    public static final String TOTP = "totp";

    /** A passkey assertion — what no Java client can produce, and why this tool still has `device-login`. */
    public static final String PASSKEY = "pk";

    /**
     * Longest a held login may claim to stand, and most tries it may claim to allow. Beyond either, the
     * server is not one this build understands — and both numbers are PRINTED as well as acted on, so an
     * absurd one is a lie on screen before it is a wrong decision.
     */
    private static final long MAX_EXPIRES_IN_SECONDS = 15 * 60;
    private static final int MAX_ATTEMPTS_REMAINING = 10;

    /** Defensive copy, so a parsed challenge cannot be edited by whoever holds the list it was built from. */
    public SecondFactorChallenge {
        methods = methods == null ? List.of() : List.copyOf(methods);
    }

    /**
     * Reads a reply, or null when it is not one.
     *
     * <p>A reply that says a factor is required but lists no method it will accept is refused whole: it
     * describes a login nothing can complete, and offering a prompt for it would spend somebody's time and
     * an attempt on a certainty.
     */
    public static SecondFactorChallenge parse(Object reply) {
        if (!(reply instanceof String text) || text.isBlank())
            return null;
        ReadOnlyAstObject object = Json.parseObjectSilently(text);
        if (object == null)
            return null;
        // Literally true, and read as a scalar rather than with getBoolean: a server answering the STRING
        // "true", or 1, is not answering this, and a lenient read here would turn any object carrying a
        // stray key of that name into a second-factor challenge.
        Object required = object.getScalar(REQUIRED_KEY);
        if (!Boolean.TRUE.equals(required))
            return null;
        // READ RAW AND TESTED, rather than through getArray or isArray. Both were tried and both threw
        // out of a sign-in where this class's whole job is to answer "that is not one of these":
        // getArray CASTS what it finds, so "methods":"totp" was a ClassCastException, and isArray(key)
        // dereferences a missing key, so a reply without the field at all was a NullPointerException.
        // The check found each in turn.
        Object methodsValue = object.get(METHODS_KEY);
        if (!(methodsValue instanceof ReadOnlyAstArray array))
            return null;
        List<String> methods = methodsOf(array);
        if (methods == null || methods.isEmpty())
            return null;
        Object expires = object.getScalar(EXPIRES_KEY);
        Object attempts = object.getScalar(ATTEMPTS_KEY);
        if (!(expires instanceof Number expiresNumber) || !(attempts instanceof Number attemptsNumber))
            return null;
        long seconds = expiresNumber.longValue();
        int tries = attemptsNumber.intValue();
        if (seconds <= 0 || tries <= 0)
            return null;
        return new SecondFactorChallenge(methods, Math.min(seconds, MAX_EXPIRES_IN_SECONDS),
                                         Math.min(tries, MAX_ATTEMPTS_REMAINING));
    }

    /**
     * The method codes, or null when one of them is not a string — the whole reply is then refused rather
     * than shortened, because a shortened list would quietly change which factors this login appears to
     * accept.
     */
    private static List<String> methodsOf(ReadOnlyAstArray array) {
        List<String> methods = new ArrayList<>(array.size());
        for (int i = 0; i < array.size(); i++) {
            // An Object local on purpose: getElement is generic and infers its type from the target, so
            // assigning it straight into a String variable or passing it to a String method asks the AST
            // for a cast it may not be able to make.
            Object element = array.getElement(i);
            if (!(element instanceof String method) || !isPlainMethodCode(method))
                return null;
            methods.add(method);
        }
        return methods;
    }

    /**
     * Whether a method code is the short, plain token the wire format says it is — {@code totp}, {@code pk},
     * {@code totp-backup}, or some future one of the same shape.
     *
     * <p><b>Because these strings are PRINTED, on a terminal, before anybody is signed in.</b> They reach the
     * operator in the prompt's explanation and in the refusal naming what the account holds, and a terminal
     * acts on what it is given: a method code carrying ANSI escapes could move the cursor, recolour or erase
     * the lines around it, and dress the next prompt up as something it is not — which matters here because
     * the next prompt asks for a credential. The reply is REFUSED rather than cleaned, which is this class's
     * rule everywhere else and the safer half of it: a server that cannot name its own factors plainly is
     * not one to complete a login with. The same reasoning as {@code FactorRequest.cap} on the server, which
     * strips control and format characters out of a browser-reported string before an approver reads it.
     */
    private static boolean isPlainMethodCode(String method) {
        if (method.isEmpty() || method.length() > MAX_METHOD_CODE_LENGTH)
            return false;
        for (int i = 0; i < method.length(); i++) {
            char c = method.charAt(i);
            boolean plain = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-';
            if (!plain)
                return false;
        }
        return true;
    }

    /** Longest a method code may be. The longest one that exists is {@code totp-backup}, at eleven. */
    private static final int MAX_METHOD_CODE_LENGTH = 32;

    /** Whether a code from an authenticator app completes this login — the only factor a terminal can answer. */
    public boolean offersTotp() {
        return methods.contains(TOTP);
    }

    /** The methods as the operator should read them, e.g. {@code totp, pk}. Never a secret, never an identity. */
    public String methodsText() {
        return String.join(", ", methods);
    }
}
