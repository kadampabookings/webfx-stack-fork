package dev.webfx.stack.db.query.cli;

/**
 * That a result can say who produced it, and can tell whether that caller is still the same one.
 *
 * <h3>Why these particular cases</h3>
 *
 * <p>Every one of them is a bug this arc actually had, or the bug next door to it. The window read the
 * host late and weighed a personal-data prompt on the wrong one; it resolved an anonymous read's host by
 * falling through to an unrelated cached session; and a slot signed out and back in as somebody else was
 * nothing but a NAME that still matched. None of that could be checked while the rules lived inside a
 * JavaFX class, which cannot be instantiated without a toolkit.
 *
 * <p><b>Probed by deletion:</b> dropping each of the three comparisons in {@code isAvailable}, and the
 * pinned clause in {@code opensNewTab}, each made this check fail; all were restored.
 *
 * @author Claude Code
 */
public class ResultOriginCheck {

    static int pass, fail;

    private static final long NOW = 1_700_000_000_000L;

    public static void main(String[] args) {
        SessionCache.Entry operator = new SessionCache.Entry("tok", "operator@example.org",
            Audience.BACK_OFFICE, "wss://staging.example.org:443", NOW);

        section("An origin says who asked, in the words the window title uses");
        ResultOrigin slot = ResultOrigin.of("super", operator);
        check("the slot, the account, the arm and the host",
              slot.describe().equals(
                  "super · operator@example.org · back-office · wss://staging.example.org:443"));
        check("a visitor says it is nobody, and where",
              ResultOrigin.visitor("wss://staging.example.org:443").describe()
                  .equals("anonymous — a signed-out visitor · wss://staging.example.org:443"));
        check("a slot whose session could not be read still names the slot",
              ResultOrigin.of("super", null).describe()
                  .equals("super — no session this window can read"));
        check("and a tab that has run nothing says nothing at all",
              ResultOrigin.NONE.describe().isEmpty() && !ResultOrigin.NONE.known());

        section("A slot is a NAME, so the same name is not the same caller");
        // The case the whole comparison exists for, and the one a slot-name check would wave through:
        // sign 'super' out, sign it back in as somebody else, and it holds a LIVE session under an
        // identical title that would answer a different question.
        SessionCache.Entry somebodyElse = new SessionCache.Entry("tok", "other@example.org",
            Audience.BACK_OFFICE, "wss://staging.example.org:443", NOW);
        check("the same session is available", slot.isAvailable(operator, null));
        check("a DIFFERENT ACCOUNT in the same slot is not",
              !slot.isAvailable(somebodyElse, null));
        check("nor the same account on the other arm",
              !slot.isAvailable(new SessionCache.Entry("tok", "operator@example.org",
                  Audience.FRONT_OFFICE, "wss://staging.example.org:443", NOW), null));
        check("nor the same account on another host — a different person entirely",
              !slot.isAvailable(new SessionCache.Entry("tok", "operator@example.org",
                  Audience.BACK_OFFICE, "wss://prod.example.org:443", NOW), null));
        check("and an empty slot is not available", !slot.isAvailable(null, null));

        section("A visitor has no session to lapse, so it asks about the host instead");
        ResultOrigin visitor = ResultOrigin.visitor("wss://staging.example.org:443");
        check("still pointed at the same host",
              visitor.isAvailable(null, "wss://staging.example.org:443"));
        check("pointed somewhere else is not the same question",
              !visitor.isAvailable(null, "wss://prod.example.org:443"));
        check("and a header naming nothing is not either", !visitor.isAvailable(null, null));
        // The bug this replaces: an anonymous read took its host from whatever session happened to be
        // cached, so a cached session could make a visitor's origin look available on the wrong host.
        check("a cached session cannot vouch for a visitor",
              !ResultOrigin.visitor("wss://prod.example.org:443").isAvailable(operator, null));

        check("nothing at all is never available", !ResultOrigin.NONE.isAvailable(operator, "wss://x:1"));

        section("A pinned result is never overwritten");
        check("an ordinary run replaces what is in front",
              !ResultRules.opensNewTab(true, false, false));
        check("a PINNED one is kept, whatever else is true",
              ResultRules.opensNewTab(true, true, false)
              && ResultRules.opensNewTab(true, true, true));
        check("the setting can only ever add a tab",
              ResultRules.opensNewTab(true, false, true));
        check("and with no tab at all there is nowhere else to put it",
              ResultRules.opensNewTab(false, false, false));

        section("Rerun is offered only when it could actually happen");
        check("the ordinary case", ResultRules.offersRerun(true, true, true, false, true));
        check("never while Run itself is refused", !ResultRules.offersRerun(false, true, true, false, true));
        check("never with nothing to repeat", !ResultRules.offersRerun(true, false, true, false, true));
        check("an exact repeat needs its caller back",
              !ResultRules.offersRerun(true, true, true, false, false));
        // The mode's whole point: a session that has gone for good stops being a reason to refuse.
        check("but asking as the current caller needs nothing from it",
              ResultRules.offersRerun(true, true, true, true, false));
        check("never for a tab a scenario filled — its 'statement' is prose, not DQL",
              !ResultRules.offersRerun(true, true, false, false, true));
        check("not even when Settings says to repeat as the caller selected now",
              !ResultRules.offersRerun(true, true, false, true, true));

        System.out.println();
        System.out.println("ResultOriginCheck: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (ok) pass++; else fail++;
    }
}
