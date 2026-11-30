package dev.webfx.stack.db.query.cli;

import dev.webfx.platform.ast.ReadOnlyAstObject;
import dev.webfx.platform.ast.json.Json;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Reads the audience out of the session token this caller holds.
 *
 * <h3>Why the CLI must read it at all</h3>
 *
 * <p>The audience is what selects the back-office scope token over the member one — through
 * {@code ThreadLocalStateHolder.isEffectivelyBackoffice()}, which reads the VERIFIED audience, never the
 * client's claim. The client's claim is only a request made at login, and several things can make the server
 * grant a different one: a {@code backoffice} flag that did not reach the login message, a login path that
 * settles the audience some other way, a server old enough not to sign the claim. A run that asked for the
 * back office and silently got the front office would exercise the member arm, pass, and report that the
 * back-office arm is sound. That is the same failure shape as the probe blind spot of 20 November, and it is
 * the reason this class exists.
 *
 * <h3>Why reading our own token is a sound answer, and where the limit is</h3>
 *
 * <p>The token is {@code base64url(payload).expiryMillis.base64url(mac)} and the payload is plain JSON — a
 * client can read it, which is by design (it is a statement the server made TO the client). What the client
 * cannot do is change it: the MAC covers the payload, so the server either reads back exactly what this method
 * read, or rejects the token entirely and the caller has no identity at all. So for the one question asked
 * here — "which audience will the server read on my next message?" — the answer taken from our own copy is the
 * server's answer.
 *
 * <p><b>It is never a grant.</b> This verifies nothing: no key is available to a client, and none is wanted.
 * Its only two uses are to CONFIRM an audience before probing and to REFUSE when it cannot be confirmed. If
 * anything here is ever consulted to decide that a caller may do something, the signature check has been
 * skipped and the value is worth nothing.
 *
 * @author Claude Code
 */
public final class TokenAudience {

    /**
     * The key the server writes the audience under, {@code PrincipalToken.AUDIENCE_KEY}, which is private
     * there. {@code TokenAudienceCheck} mints with the real minter and reads back through here, so a rename on
     * that side fails a check rather than quietly producing "cannot tell".
     */
    private static final String AUDIENCE_KEY = "$aud";

    private static final char SEPARATOR = '.';

    private TokenAudience() {}

    /**
     * The audience signed into this token, or null when it cannot be read.
     *
     * <p>Null for every reason — no token, wrong shape, payload that is not JSON, no audience claim, an
     * audience code this build does not know — and the caller has one thing to do about all of them: refuse to
     * probe. Distinguishing them would invite treating some as benign, and none is: each means the tool cannot
     * say which arm it is about to test.
     *
     * <p>Note what is NOT inferred. A token minted before the claim existed carries none, and the server falls
     * back to its lifetime tier for those. That fallback is the server's to make on a token it has verified;
     * repeating it here from an unverified copy would be guessing an answer in the one place the whole point is
     * not to.
     */
    /**
     * Why a token could not be read as naming an arm — or null when it could.
     *
     * <p><b>These were one null until 2026-11-28, and collapsing them cost three runs.</b> The refusal they
     * produce says "the server is not signing an audience into its tokens and this tool cannot be trusted",
     * which is TRUE of the last two and false of the first four: a token that is absent, misshapen or
     * unparseable says nothing about what the server signs. A reader meeting it for the first time
     * reasonably goes looking at the server, and the code could not have known that was where to look.
     *
     * <p>What the operator DOES about it is still the same for all six, which is why they stayed one for so
     * long. But what an operator does and what a reader concludes are different things, and only the second
     * needed the detail.
     */
    public enum Unreadable {
        NO_TOKEN("this run holds no session token at all — the client state has none, which is about this"
                 + " run rather than about the server"),
        NOT_TOKEN_SHAPED("the token has no payload separator, so it is not one this server minted"),
        NOT_BASE64("the token's payload is not base64url, so it is not one this server minted"),
        UNREADABLE_PAYLOAD("the token's payload is not JSON this build can read"),
        NO_AUDIENCE_CLAIM("the token carries no audience claim — either it was minted before the claim"
                          + " existed, or the server is not signing one"),
        UNKNOWN_AUDIENCE_CODE("the token names an audience code this build does not know");

        private final String explanation;

        Unreadable(String explanation) {
            this.explanation = explanation;
        }

        public String explanation() {
            return explanation;
        }

        /** Whether this reason is evidence about the SERVER rather than about this run. */
        public boolean blamesTheServer() {
            return this == NO_AUDIENCE_CLAIM || this == UNKNOWN_AUDIENCE_CODE;
        }
    }

    /**
     * The arm this token was minted for, or null when it does not say.
     *
     * <p>Note what is NOT inferred. A token minted before the claim existed carries none, and the server
     * falls back to its lifetime tier for those. That fallback is the server's to make on a token it has
     * verified; repeating it here from an unverified copy would be guessing an answer in the one place the
     * whole point is not to.
     */
    public static Audience of(String token) {
        return read(token).audience();
    }

    /** Why this token does not name an arm, or null when it does. */
    public static Unreadable unreadable(String token) {
        return read(token).reason();
    }

    /** Exactly one of the two is set. */
    private record Read(Audience audience, Unreadable reason) {}

    private static Read read(String token) {
        if (token == null)
            return new Read(null, Unreadable.NO_TOKEN);
        int firstSeparator = token.indexOf(SEPARATOR);
        if (firstSeparator <= 0)
            return new Read(null, Unreadable.NOT_TOKEN_SHAPED);
        String payload;
        try {
            payload = new String(Base64.getUrlDecoder().decode(token.substring(0, firstSeparator)),
                                 StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return new Read(null, Unreadable.NOT_BASE64);
        }
        ReadOnlyAstObject object;
        try {
            object = Json.parseObject(payload);
        } catch (RuntimeException e) {
            return new Read(null, Unreadable.UNREADABLE_PAYLOAD);
        }
        if (object == null)
            return new Read(null, Unreadable.UNREADABLE_PAYLOAD);
        String code = object.getString(AUDIENCE_KEY);
        if (code == null)
            return new Read(null, Unreadable.NO_AUDIENCE_CLAIM);
        Audience audience = Audience.ofTokenCode(code);
        return audience == null ? new Read(null, Unreadable.UNKNOWN_AUDIENCE_CODE) : new Read(audience, null);
    }

    public static String refusal(String token, Audience requested) {
        Read read = read(token);
        Audience actual = read.audience();
        if (actual == null) {
            Unreadable why = read.reason();
            // The instruction is the same for all six and the DIAGNOSIS is not, so both are given and the
            // server is blamed only where the reason is evidence about it.
            return "This session's token does not say which audience it was minted for, so the tool cannot"
                   + " confirm it is about to test the " + requested.optionValue() + " arm: " + why.explanation()
                   + ". Sign in again"
                   + (why.blamesTheServer()
                      ? "; if it persists, the server is not signing an audience into its tokens and this"
                        + " tool cannot be trusted to be testing the arm it names."
                      : " — and note this says nothing about what the server signs, only about what this run"
                        + " is holding.");
        }
        if (actual != requested)
            return "This session is a " + actual.optionValue() + " session, but " + requested.optionValue()
                   + " was asked for. Probing now would measure the " + actual.optionValue() + " arm and"
                   + " report it under the other one. Sign out and sign in again with --audience "
                   + requested.optionValue() + ".";
        return null;
    }
}
