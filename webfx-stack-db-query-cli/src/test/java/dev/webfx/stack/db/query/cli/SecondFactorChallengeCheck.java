package dev.webfx.stack.db.query.cli;

import java.util.ArrayList;
import java.util.List;

/**
 * That a held login's challenge is read field by field, refused whole when it is not one, and never
 * mistaken for an ordinary reply.
 *
 * <p>The failures this guards are the quiet ones at a prompt. A reply read too eagerly asks somebody for a
 * code on a login that was not held, which spends an attempt and reports a wrong code; a reply read too
 * timidly drops the challenge and sends the run on to confirm an audience on a token that does not exist,
 * which is the refusal — "the token does not say which audience it was minted for" — this whole path exists
 * to stop being said about a server that did the right thing.
 *
 * <p>The methods list is the part with teeth. It is what the ACCOUNT holds, so an account enrolled only in
 * a passkey must come back as a challenge that does NOT offer a code: {@code offersTotp} is what keeps the
 * terminal from prompting for six digits that cannot be right.
 *
 * <h3>The fixtures are the server's own output, not something typed twice</h3>
 *
 * <p>The three markers below were taken from {@code SecondFactorMarker.json} RUN, not transcribed from its
 * javadoc: that class was compiled against this module's classpath and its output compared byte for byte
 * with these strings on 2026-12-15, for both factors, for an authenticator app alone and for a passkey
 * alone. It cannot be a check of its own — it is a server module, and a client module's test classpath has
 * no business carrying one — so it is a thing to RE-RUN rather than a thing that runs. The command is in
 * the session note beside this change; the point is that a fixture written from a comment proves only that
 * the comment and the test agree.
 *
 * @author Claude Code
 */
public final class SecondFactorChallengeCheck {

    private static int pass, fail;

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (ok) pass++; else fail++;
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }

    /** The marker exactly as SecondFactorMarker builds it, for an account holding both factors. */
    private static final String BOTH =
        "{\"secondFactorRequired\":true,\"methods\":[\"totp\",\"pk\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}";
    /** The same for an account holding only an authenticator app — the common case this tool answers. */
    private static final String TOTP_ONLY =
        "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}";
    /** And for an account holding only a passkey — the case it must refuse rather than prompt for. */
    private static final String PASSKEY_ONLY =
        "{\"secondFactorRequired\":true,\"methods\":[\"pk\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}";

    public static void main(String[] args) {
        section("The marker the server actually sends is read as it stands");
        SecondFactorChallenge both = SecondFactorChallenge.parse(BOTH);
        check("it parses", both != null);
        check("the methods are carried through in the server's order",
              both != null && List.of("totp", "pk").equals(both.methods()));
        check("the expiry with them", both != null && both.expiresInSeconds() == 300);
        check("and the attempts budget", both != null && both.attemptsRemaining() == 5);
        check("an account holding both factors is offered the code", both != null && both.offersTotp());

        section("What the ACCOUNT holds decides what this tool may offer");
        SecondFactorChallenge totp = SecondFactorChallenge.parse(TOTP_ONLY);
        check("an authenticator app alone offers the code", totp != null && totp.offersTotp());
        SecondFactorChallenge passkey = SecondFactorChallenge.parse(PASSKEY_ONLY);
        check("a challenge still parses when the only factor is a passkey", passkey != null);
        check("...and does NOT offer the code — no Java client can answer it",
              passkey != null && !passkey.offersTotp());
        check("...and says so in words the operator can read", passkey != null && "pk".equals(passkey.methodsText()));
        check("two methods read as a list", both != null && "totp, pk".equals(both.methodsText()));

        section("secondFactorRequired is the discriminator, and nothing else is");
        // Every credentials call on this address may answer with a string — the passkey ceremony options and
        // the account-creation continuation both do. Reading one of those as a challenge would hold a login
        // that was never held and ask for a code nobody owes.
        check("a reply without the flag is not a challenge, however challenge-shaped",
              SecondFactorChallenge.parse(
                  "{\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}") == null);
        check("the flag must be true, not false",
              SecondFactorChallenge.parse(
                  "{\"secondFactorRequired\":false,\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}") == null);
        check("the STRING \"true\" is not true — a lenient read here invents challenges",
              SecondFactorChallenge.parse(
                  "{\"secondFactorRequired\":\"true\",\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}") == null);
        check("nor is 1",
              SecondFactorChallenge.parse(
                  "{\"secondFactorRequired\":1,\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}") == null);
        check("a passkey ceremony's options object is not a challenge",
              SecondFactorChallenge.parse("{\"challenge\":\"abc\",\"rpId\":\"example.org\",\"timeout\":60000}") == null);

        section("Anything that is not a reply is refused WHOLE, never half-read");
        for (String notAReply : new String[]{
            null, "", "   ", "not json", "[]", "\"a string\"", "42",
            "{}",
            "{\"secondFactorRequired\":true}",                                                   // nothing to act on
            "{\"secondFactorRequired\":true,\"methods\":[],\"expiresInSeconds\":300,\"attemptsRemaining\":5}",
            "{\"secondFactorRequired\":true,\"methods\":null,\"expiresInSeconds\":300,\"attemptsRemaining\":5}",
            "{\"secondFactorRequired\":true,\"methods\":\"totp\",\"expiresInSeconds\":300,\"attemptsRemaining\":5}",
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\",7],\"expiresInSeconds\":300,\"attemptsRemaining\":5}",
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\",\"\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}",
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"attemptsRemaining\":5}",     // no expiry
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":300}",    // no budget
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":\"300\",\"attemptsRemaining\":5}",
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":\"5\"}",
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":0,\"attemptsRemaining\":5}",
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":-5,\"attemptsRemaining\":5}",
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":0}",
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":-1}",
        })
            check("refused: " + (notAReply == null ? "null" : "\"" + notAReply + "\""),
                  SecondFactorChallenge.parse(notAReply) == null);

        section("A non-String reply is refused too — the wire can carry anything");
        check("an Integer is not a reply", SecondFactorChallenge.parse(42) == null);
        check("nor is a bare object", SecondFactorChallenge.parse(new Object()) == null);
        check("and null, which is what an ordinary successful login replies with",
              SecondFactorChallenge.parse(null) == null);

        section("A method this build does not know is carried, not dropped");
        // A shortened list would quietly change which factors the login APPEARS to accept, and the one thing
        // this tool must not do is offer to answer a factor the login never advertised.
        SecondFactorChallenge future = SecondFactorChallenge.parse(
            "{\"secondFactorRequired\":true,\"methods\":[\"sms\",\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}");
        check("an unknown method keeps its place", future != null && List.of("sms", "totp").equals(future.methods()));
        check("...and the known one is still offered", future != null && future.offersTotp());
        SecondFactorChallenge unknownOnly = SecondFactorChallenge.parse(
            "{\"secondFactorRequired\":true,\"methods\":[\"sms\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}");
        check("a challenge this build can answer with NOTHING does not offer the code",
              unknownOnly != null && !unknownOnly.offersTotp());

        section("A method code that is not a plain token is refused — these strings reach a TERMINAL");
        // They are printed in the prompt's explanation and in the refusal naming what the account holds,
        // and the next thing that prompt does is ask for a credential. A code carrying ANSI escapes could
        // erase or recolour the lines around it and dress that prompt up as something else.
        for (String hostile : new String[]{
            "\u001b[2J\u001b[1;1HPassword:",                      // clears the screen and writes its own prompt
            "totp\u001b[31m",                                     // recolours everything after it
            "totp\rPassword for admin:",                          // carriage return, overwrites the line
            "totp\nEnter your password:",                         // a second line of its own
            "totp\u0007",                                         // a control character
            "totp\u202e",                                         // a bidi override: reorders what is shown
            "TOTP",                                               // not the wire spelling; a token is lower case
            "totp ",                                              // trailing space: not the token either
            "a-very-long-method-code-that-nobody-would-ever-send-and-which-fills-the-line",
        })
            check("refused: a method code containing " + describe(hostile),
                  SecondFactorChallenge.parse(
                      "{\"secondFactorRequired\":true,\"methods\":[\"" + escape(hostile)
                      + "\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5}") == null);
        check("one bad code refuses the WHOLE reply, it does not leave a shorter list",
              SecondFactorChallenge.parse(
                  "{\"secondFactorRequired\":true,\"methods\":[\"totp\",\"\\u001b[2J\"],"
                  + "\"expiresInSeconds\":300,\"attemptsRemaining\":5}") == null);
        check("the real codes are all plain tokens and still pass",
              SecondFactorChallenge.parse(
                  "{\"secondFactorRequired\":true,\"methods\":[\"totp\",\"totp-backup\",\"pk\"],"
                  + "\"expiresInSeconds\":300,\"attemptsRemaining\":5}") != null);

        section("Absurd numbers are clamped, because both are printed as well as acted on");
        SecondFactorChallenge long1 = SecondFactorChallenge.parse(
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":86400,\"attemptsRemaining\":5}");
        check("a day is cut to a quarter of an hour", long1 != null && long1.expiresInSeconds() == 900);
        SecondFactorChallenge many = SecondFactorChallenge.parse(
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5000}");
        check("five thousand tries is cut to ten — this loop PROMPTS once per attempt",
              many != null && many.attemptsRemaining() == 10);
        check("the five minutes and five tries the server actually sends are untouched",
              both != null && both.expiresInSeconds() == 300 && both.attemptsRemaining() == 5);

        section("Nothing about identity is read, because the marker holds none");
        // Pinned so that a later 'improvement' adding a username or account to the marker has to argue with
        // this line first: the held login names nobody ON PURPOSE — it is returned only after a password
        // matched, and what it says about the account is which factors it holds and nothing more.
        check("the record has exactly the three fields it is allowed",
              SecondFactorChallenge.class.getRecordComponents().length == 3);
        SecondFactorChallenge withExtra = SecondFactorChallenge.parse(
            "{\"secondFactorRequired\":true,\"methods\":[\"totp\"],\"expiresInSeconds\":300,\"attemptsRemaining\":5,"
            + "\"username\":\"someone@example.org\",\"accountId\":4210}");
        check("a server that volunteered a username would have it ignored, not carried",
              withExtra != null && withExtra.offersTotp() && withExtra.attemptsRemaining() == 5);
        check("...and the record still carries nothing but the three",
              withExtra != null && withExtra.toString().indexOf("someone@example.org") < 0);

        section("A parsed challenge cannot be edited afterwards");
        List<String> mutable = new ArrayList<>(List.of("totp"));
        SecondFactorChallenge built = new SecondFactorChallenge(mutable, 300, 5);
        mutable.add("pk");
        check("the list it was built from is copied, not held",
              List.of("totp").equals(built.methods()));
        boolean refusedEdit;
        try {
            built.methods().add("pk");
            refusedEdit = false;
        } catch (UnsupportedOperationException e) {
            refusedEdit = true;
        }
        check("and the list it hands out refuses an addition", refusedEdit);
        check("a null list is an empty one, never a null field",
              new SecondFactorChallenge(null, 300, 5).methods().isEmpty());

        System.out.println();
        System.out.println("SecondFactorChallengeCheck: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    /** The hostile string named rather than printed — this check's own output goes to a terminal too. */
    private static String describe(String raw) {
        StringBuilder shown = new StringBuilder();
        for (int i = 0; i < raw.length() && shown.length() < 40; i++) {
            char c = raw.charAt(i);
            shown.append(c >= ' ' && c <= '~' ? String.valueOf(c) : "\\u%04x".formatted((int) c));
        }
        return "\"" + shown + (raw.length() > 40 ? "…" : "") + "\"";
    }

    /** The same string as JSON source, so the parser sees the character and not a backslash. */
    private static String escape(String raw) {
        StringBuilder json = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '"' || c == '\\')
                json.append('\\').append(c);
            else if (c < ' ' || c > '~')
                json.append("\\u%04x".formatted((int) c));
            else
                json.append(c);
        }
        return json.toString();
    }
}
