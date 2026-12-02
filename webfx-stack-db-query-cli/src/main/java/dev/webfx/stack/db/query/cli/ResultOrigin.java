package dev.webfx.stack.db.query.cli;

import java.util.Objects;

/**
 * Who produced a result and where — captured when a run starts, and compared when it is repeated.
 *
 * <h3>Why this is a type and not four fields on a window</h3>
 *
 * <p>It was four fields on a window, and both of the bugs this session found in the result pane were
 * about them. The first read the host LATE, off the caller picker, at the moment Copy was pressed — fine
 * while one answer was on screen, wrong the moment a pinned tab could outlive the picker's selection,
 * and wrong in the direction that skipped a personal-data prompt. The second resolved an anonymous read's
 * host by falling through to whatever session happened to be in the cache, which was right by coincidence
 * because one window usually talks to one server.
 *
 * <p>Neither was a hard bug to see once written down. Both were invisible while the rule lived inside a
 * JavaFX class that nothing can instantiate without a toolkit — so there was nowhere to state them except
 * in prose, and prose does not fail a build. Here they are ordinary data and an ordinary comparison,
 * checked by {@code ResultOriginCheck}.
 *
 * @param anonymous whether the read was made with NO session, which is a different question from a slot
 * @param slot      the cache slot it was asked as, or null for a visitor
 * @param username  the account, which is what a slot NAME does not pin down
 * @param arm       the audience's option value, or "" when it was not recorded
 * @param server    the host, as {@code ServerEndpoint.describe()} canonicalises it
 */
public record ResultOrigin(boolean anonymous, String slot, String username, String arm, String server) {

    /** A result that has not been produced yet. Says nothing, and can never be repeated. */
    public static final ResultOrigin NONE = new ResultOrigin(false, null, "", "", null);

    /** A read made with no session at all, against the host the window was pointed at. */
    public static ResultOrigin visitor(String server) {
        return new ResultOrigin(true, null, "", "", server);
    }

    /**
     * A read made as a cached session.
     *
     * <p>A null entry still records the SLOT, because a tab that ran as a slot whose session has since
     * gone unreadable should say which slot it was, not pretend it had no caller.
     */
    public static ResultOrigin of(String slot, SessionCache.Entry entry) {
        if (entry == null)
            return new ResultOrigin(false, slot, "", "", null);
        return new ResultOrigin(false, slot, String.valueOf(entry.username()),
                                entry.audience() == null ? "" : entry.audience().optionValue(),
                                entry.server());
    }

    /** Whether anything was recorded at all. {@link #NONE} is the only origin for which this is false. */
    public boolean known() {
        return anonymous || slot != null;
    }

    /**
     * One line naming who asked and where, for the strip above a result.
     *
     * <p>Spelled the way the window title spells a caller, so the two cannot be read as different facts.
     */
    public String describe() {
        if (!known())
            return "";
        if (anonymous)
            return "anonymous — a signed-out visitor" + (server == null ? "" : " · " + server);
        if (username.isEmpty())
            return slot + " — no session this window can read";
        return slot + " · " + username + " · " + (arm.isEmpty() ? "unknown arm" : arm) + " · " + server;
    }

    /**
     * Whether this result can be asked again EXACTLY as it was asked.
     *
     * <p>Three parts for a session, and not "does that slot still hold one". A slot is a name over an
     * account, an arm and a host, and all three decide what a read returns: sign a slot out and back in
     * as somebody else and it holds a live session that would answer a different question. Repeating
     * onto that is the quiet substitution the whole window is arranged to prevent, so it is refused.
     *
     * <p>A visitor has no session to lapse, so it asks the other question — is the window still pointed
     * at the host those rows came from. A null host was never recorded and can never match.
     *
     * @param held         what the slot holds now, or null when it holds nothing
     * @param windowServer the host the window is pointed at now, for the visitor case
     */
    public boolean isAvailable(SessionCache.Entry held, String windowServer) {
        if (!known())
            return false;
        if (anonymous)
            return server != null && server.equals(windowServer);
        return held != null
               && Objects.equals(String.valueOf(held.username()), username)
               && Objects.equals(held.audience() == null ? "" : held.audience().optionValue(), arm)
               && Objects.equals(held.server(), server);
    }
}
