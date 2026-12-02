package dev.webfx.stack.db.query.cli;

/**
 * The two decisions the result pane makes that are worth being able to fail a build over.
 *
 * <p>Both are a line of boolean logic, which is exactly why they are here: a line of boolean logic inside
 * a JavaFX class is a line nothing can execute without a toolkit, so it can only be argued about in a
 * comment. These are the rules a reader would want pinned — a pinned result is never overwritten, and a
 * repeat is never offered when it could not be an exact repeat — and pinned is what they now are.
 *
 * @author Claude Code
 */
public final class ResultRules {

    private ResultRules() {
    }

    /**
     * Whether an answer must open a tab of its own rather than replacing what is in front.
     *
     * <p><b>A pinned tab is never overwritten</b>, whatever the setting says, and that is the invariant
     * worth stating out loud: "keep this" has to mean it, or the next run quietly takes away the half of
     * a comparison somebody asked to hold on to. The setting can only ever ADD a new tab.
     *
     * @param hasCurrentTab   whether there is a tab in front at all
     * @param currentIsPinned whether the operator asked to keep what is in it
     * @param settingAsksNew  whether Settings says every repeat opens its own tab
     */
    public static boolean opensNewTab(boolean hasCurrentTab, boolean currentIsPinned,
                                      boolean settingAsksNew) {
        return !hasCurrentTab || currentIsPinned || settingAsksNew;
    }

    /**
     * Whether Rerun may be offered for the tab in front.
     *
     * <p>Derived from whether RUN is offered rather than re-deciding it: Run is refused for no server, no
     * session, a session on the wrong host, a run in flight and an analysis in flight, and every one of
     * those is equally a reason a repeat cannot happen. Spelling them out a second time would be five
     * chances to miss one, and the symptom is a live-looking button that fails when pressed.
     *
     * <p>The last two are the interesting pair. A repeat needs something to repeat, so a tab that has
     * run nothing offers nothing. And only an EXACT repeat can be refused for a lapsed session — asking
     * as whoever is selected now needs nothing at all from the caller that produced the tab, which is
     * what makes that mode worth having when a session has gone for good.
     *
     * <h3>Why "has one" and "can ask it again" are two questions</h3>
     *
     * <p>Because a tab's statement is also its LABEL, and not everything that fills a tab is a
     * statement. A scenario run fills one with a name and a sentence of prose — "in-progress — Every
     * probe whose control is being built…" — so that the result says what produced it. Asked only
     * whether that is blank, Rerun offered itself on such a tab and would have sent the prose to the
     * server as DQL. Nothing would have been lost but the error is the wrong shape: a button whose
     * label promises an exact repeat, doing something that was never asked.
     *
     * @param hasStatement         whether this tab records what filled it
     * @param statementIsExecutable whether that record is a statement rather than a description
     */
    public static boolean offersRerun(boolean runOffered, boolean hasStatement,
                                      boolean statementIsExecutable,
                                      boolean usesCurrentSession, boolean originAvailable) {
        return runOffered && hasStatement && statementIsExecutable
               && (usesCurrentSession || originAvailable);
    }
}
