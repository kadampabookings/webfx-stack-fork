package dev.webfx.stack.db.query.cli;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.SlotNames.Purpose.GUEST_SESSION;
import static dev.webfx.stack.db.query.cli.SlotNames.Purpose.ORDINARY;
import static dev.webfx.stack.db.query.cli.SlotNames.Purpose.SUPER_ADMINISTRATOR;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * That a sign-in lands where the convention says, and refuses rather than replacing somebody.
 *
 * <h3>What is actually at risk here</h3>
 *
 * <p>Naming slots looks cosmetic and is not. Before the convention an unqualified signin wrote
 * {@code default} and could therefore only overwrite the drawer nobody had named; a DERIVED name reaches
 * into a named one, and without {@code occupantProblem} the very first {@code signin} of the day would end
 * whichever colleague's session happened to be in {@code bo} — silently, because a sign-in that works looks
 * the same either way and the loss shows up later as a slot that is somebody else.
 *
 * <p>The other half is drift. {@code fo} and {@code bo} are the arm's own token codes, so a check that
 * merely asserted the two strings would pass for ever while meaning less and less. It asserts the identity
 * instead.
 *
 * @author Claude Code
 */
public final class SlotNamesCheck {

    private static final String SERVER = "wss://staging.kadampabookings.org:443";
    private static final String OTHER_SERVER = "ws://localhost:8080";

    public static void main(String[] args) {
        section("The arm names the drawer, in the arm's own vocabulary");
        check("back-office signs into 'bo'",
              "bo".equals(SlotNames.suggested(Audience.BACK_OFFICE, ORDINARY)));
        check("front-office into 'fo'",
              "fo".equals(SlotNames.suggested(Audience.FRONT_OFFICE, ORDINARY)));
        // THE ANTI-DRIFT ASSERTION. Not "it equals bo" -- that would survive the two vocabularies parting
        // company. The slot is named by the same code the server signs into $aud, and this says so.
        for (Audience arm : Audience.values())
            check("'" + arm.optionValue() + "' takes its slot name from its own token code",
                  arm.tokenCode().equals(SlotNames.suggested(arm, ORDINARY)));

        section("A guest goes in 'g', on either arm");
        check("front-office guest", SlotNames.GUEST.equals(SlotNames.suggested(Audience.FRONT_OFFICE, GUEST_SESSION)));
        check("back-office guest too, since the server mints whichever was asked for",
              SlotNames.GUEST.equals(SlotNames.suggested(Audience.BACK_OFFICE, GUEST_SESSION)));

        section("Every name this can produce is a name the cache will take");
        // A derived slot name that SessionCache refuses would turn a sign-in into an error about its own
        // bookkeeping. Checked across the whole product rather than spot-checked.
        for (Audience arm : Audience.values())
            for (SlotNames.Purpose purpose : SlotNames.Purpose.values())
                check("'" + SlotNames.suggested(arm, purpose) + "' is usable (" + purpose + ")",
                      SessionCache.slotNameProblem(SlotNames.suggested(arm, purpose)) == null);
        check("an unknown arm falls back to 'default' rather than to nothing",
              SessionCache.DEFAULT_SLOT.equals(SlotNames.suggested(null, ORDINARY)));
        check("and so does a missing purpose, by behaving like an ordinary sign-in",
              "bo".equals(SlotNames.suggested(Audience.BACK_OFFICE, null)));

        section("'super' is ASKED FOR, never inferred");
        // The distinction the window's "back-office (super user)" entry makes it worth stating precisely.
        // That entry does not weaken this: the operator picked it, exactly as they would have typed
        // '--as super'. What must never happen is 'super' falling out of a FACT -- an arm, a token, a
        // reply -- because the session cache records no entitlement and the server is the only thing that
        // knows. If the first loop ever fails, something has begun guessing at one.
        for (Audience arm : Audience.values()) {
            check("nothing about an ordinary " + arm.optionValue() + " session makes it 'super'",
                  !SlotNames.SUPER.equals(SlotNames.suggested(arm, ORDINARY)));
            check("nor about a guest on " + arm.optionValue(),
                  !SlotNames.SUPER.equals(SlotNames.suggested(arm, GUEST_SESSION)));
        }
        check("and asking for it is the one thing that produces it",
              SlotNames.SUPER.equals(SlotNames.suggested(Audience.BACK_OFFICE, SUPER_ADMINISTRATOR)));
        check("'super' is a name the cache will take", SessionCache.slotNameProblem(SlotNames.SUPER) == null);

        section("A free slot is taken without ceremony");
        check("nothing held, nothing to say",
              SlotNames.occupantProblem("bo", null, "alice", Audience.BACK_OFFICE, SERVER) == null);

        section("Yourself is a refresh, not a replacement");
        check("same name, same arm, same server",
              SlotNames.occupantProblem("bo", entry("alice", Audience.BACK_OFFICE, SERVER),
                                        "alice", Audience.BACK_OFFICE, SERVER) == null);

        section("Somebody else is refused, and named");
        String taken = SlotNames.occupantProblem("bo", entry("alice", Audience.BACK_OFFICE, SERVER),
                                                 "bob", Audience.BACK_OFFICE, SERVER);
        check("a different username conflicts", taken != null);
        check("the slot is named, so the operator knows which one to free", taken.contains("'bo'"));
        check("and the occupant, so they know whose session it is", taken.contains("alice"));
        check("with the arm", taken.contains("back-office"));
        check("and where, because the same name on another host is another person",
              taken.contains("staging"));
        // The Entry this was handed carries a live token. A refusal is printed, so it must carry none.
        check("the refusal carries no token", !taken.contains("tok-alice"));

        section("All three parts of an identity count");
        check("the same name on the other arm is a different session",
              SlotNames.occupantProblem("bo", entry("alice", Audience.FRONT_OFFICE, SERVER),
                                        "alice", Audience.BACK_OFFICE, SERVER) != null);
        check("the same name on another server is a different person",
              SlotNames.occupantProblem("bo", entry("alice", Audience.BACK_OFFICE, OTHER_SERVER),
                                        "alice", Audience.BACK_OFFICE, SERVER) != null);

        section("Two guests count as one identity — the documented consequence, pinned so it stays a choice");
        // A guest's cached username is the literal "guest", never the email, so the tool genuinely cannot
        // tell two cart links apart. Redeeming a second one therefore replaces the first in 'g'. Asserted
        // rather than left to be discovered, because the day it changes it should change on purpose.
        check("a second cart link reuses 'g' instead of refusing",
              SlotNames.occupantProblem("g", entry("guest", Audience.FRONT_OFFICE, SERVER),
                                        "guest", Audience.FRONT_OFFICE, SERVER) == null);

        section("A half-readable entry still produces a sentence rather than a stack trace");
        check("a null arm on the held entry does not throw",
              SlotNames.occupantProblem("bo", entry("alice", null, SERVER),
                                        "bob", Audience.BACK_OFFICE, SERVER) != null);

        System.exit(report("SlotNamesCheck"));
    }

    private static SessionCache.Entry entry(String username, Audience arm, String server) {
        return new SessionCache.Entry("tok-" + username, username, arm, server, System.currentTimeMillis());
    }
}
