package dev.webfx.stack.db.query.cli;

import java.util.Objects;

/**
 * What a sign-in calls the slot it lands in when the operator does not say, and when it must refuse to.
 *
 * <h3>Why a convention at all</h3>
 *
 * <p>This is a tool whose entire purpose is that the identity on screen is unambiguous: a plausible number
 * from the wrong caller looks exactly like a plausible number from the right one. {@code default} says
 * nothing, and with four identities open at once that stops being cosmetic — {@code bo:alice@staging} says
 * at a glance what {@code default:alice@staging} does not.
 *
 * <p>It also gives a feature something to look for. Analysing the plan of a scoped read needs a
 * super-administrator session to arm it and read it back, and no front end can tell which slot holds one:
 * the cache records a username, an arm and a server, never an entitlement. A convention is the answer, and
 * {@link #SUPER} is where that feature looks.
 *
 * <h3>Three of the four names are facts; one is a claim</h3>
 *
 * <p>{@code fo} and {@code bo} are not strings invented here. They are {@link Audience#tokenCode()} — the
 * codes the server signs into the token's {@code $aud} claim — so the drawer is named by the same vocabulary
 * the arm is, and {@code TokenAudienceCheck} already pins those codes against the real minter. Every sign-in
 * path requires its arm, and {@code SignIn.accept} signs a wrong-arm session out rather than caching it, so
 * by the time a slot is named the arm is CONFIRMED rather than requested. The tool cannot be wrong about it.
 *
 * <p>{@link #SUPER} is the exception, and deliberately so: it is the operator's claim, never verified here.
 * The server decides on every call, so a slot called {@code super} holding an account that is not one gets
 * the ordinary refusal and the wrong guess costs exactly one refused call. Nobody should later "simplify"
 * this by trusting the name, and nothing should try to verify it by attempting a privileged read — that
 * cleverness would become load-bearing, and then it would be wrong.
 *
 * <p>The window offering "back-office (super)" in its picker does not change that. It is a shortcut
 * for TYPING {@code super}, not an inference: the operator still asserts it, and nothing on either side of
 * the connection is consulted. The claim stays a claim; only the keystrokes are saved.
 *
 * @author Claude Code
 */
public final class SlotNames {

    /**
     * A redeemed cart link. One letter because the caller label printed beside it already reads
     * {@code guest} — {@code g:guest@staging} rather than {@code guest:guest@staging}.
     */
    public static final String GUEST = "g";

    /** A super administrator: the one name here that is claimed rather than derived. See the class note. */
    public static final String SUPER = "super";

    /**
     * What a sign-in is for, as far as naming its drawer goes.
     *
     * <p>Two of these follow from facts the tool holds. The third does not, and that is the whole of the
     * distinction this enum exists to keep visible.
     */
    public enum Purpose {

        /** An ordinary session. The arm names the slot, in the arm's own vocabulary. */
        ORDINARY,

        /** A redeemed cart link, whichever arm the server minted it for. */
        GUEST_SESSION,

        /**
         * A super administrator — <b>because the operator said so</b>, which is the only way this value is
         * ever reached: a picker entry they chose, or {@code --as super} they typed. Nothing the server
         * returns and nothing in a token produces it, and nothing here verifies it. See the class note.
         */
        SUPER_ADMINISTRATOR
    }

    private SlotNames() {
    }

    /**
     * The slot a sign-in should land in when none was named.
     *
     * <p>Falls back to {@link SessionCache#DEFAULT_SLOT} if a derived name could ever stop being a usable
     * slot name. Two lines, and they turn a future rename on the minting side into a slot called
     * {@code default} rather than a sign-in that dies on its own slot name.
     */
    public static String suggested(Audience arm, Purpose purpose) {
        String name = switch (purpose == null ? Purpose.ORDINARY : purpose) {
            case GUEST_SESSION -> GUEST;
            case SUPER_ADMINISTRATOR -> SUPER;
            case ORDINARY -> arm == null ? SessionCache.DEFAULT_SLOT : arm.tokenCode();
        };
        return SessionCache.slotNameProblem(name) == null ? name : SessionCache.DEFAULT_SLOT;
    }

    /**
     * Why this sign-in must not land in that slot, or null when it may.
     *
     * <h3>The guarantee this buys back</h3>
     *
     * <p>Before the convention, an unqualified sign-in wrote {@code default} and so could only ever overwrite
     * the unnamed drawer — "an unqualified signin cannot overwrite an identity you did not name", as the help
     * puts it. A DERIVED default reaches into a NAMED drawer instead, which breaks that guarantee unless
     * something restores it. This is that something: the derived name is taken when the slot is free or holds
     * the same identity, and otherwise the sign-in refuses and names the occupant rather than guessing.
     *
     * <p>No suffixing. A {@code bo-2} nobody chose is a drawer nobody recognises next week, which defeats the
     * point of the name saying what the session is. The operator names the second one.
     *
     * <h3>Two guests count as the same identity, knowingly</h3>
     *
     * <p>A guest's cached username is the literal {@code guest} — never the email, on purpose — so two
     * different cart links are indistinguishable here and compare as one identity. The consequence is that
     * redeeming a second link replaces the first in {@code g} without a refusal. Accepted rather than
     * overlooked: a guest session is throwaway, the operator is by definition holding the link that mints
     * another, and the line the sign-in prints names the slot it wrote. Distinguishing them would mean
     * persisting something derived from a cart uuid, which is a credential and does not belong on disk.
     *
     * @param slot   the slot about to be written, named in the message
     * @param held   what is in it, or null when it is free — which includes a slot whose token has
     *               expired, since the cache drops the token and {@code load} then answers null for it
     * @param username the caller label this sign-in will cache — for a device login, the operator's label
     * @param arm    the arm being signed into
     * @param server the endpoint, as {@code ServerEndpoint.describe()} canonicalises it, which is the form
     *               the cache stores
     */
    public static String occupantProblem(String slot, SessionCache.Entry held,
                                         String username, Audience arm, String server) {
        if (held == null || isSameIdentity(held, username, arm, server))
            return null;
        return "'" + slot + "' already holds " + held.username()
               + " (" + (held.audience() == null ? "?" : held.audience().optionValue())
               + " on " + ServerEndpoint.hostLabel(held.server()) + ")";
    }

    /**
     * Whether writing this slot would refresh what is in it rather than replace somebody else.
     *
     * <p>All three parts, because any one of them differing makes it a different session: the same name on
     * the other arm is a different token with different reach, and the same name on another server is a
     * different person entirely.
     */
    private static boolean isSameIdentity(SessionCache.Entry held, String username, Audience arm, String server) {
        return held.audience() == arm
               && Objects.equals(held.username(), username)
               && Objects.equals(held.server(), server);
    }
}
