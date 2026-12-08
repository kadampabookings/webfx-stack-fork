package dev.webfx.stack.db.query;

import dev.webfx.platform.console.Console;

import java.util.HashSet;
import java.util.Set;

/**
 * The check every query arriving FROM A CLIENT passes before it runs.
 *
 * <h3>What it stops, and what it does not</h3>
 *
 * <p>Two things, both of which turn reading into signing in as somebody:
 *
 * <ul>
 *   <li><b>Raw SQL.</b> A query argument with no language is executed as written, which skips the DQL compiler
 *       and everything that inspects what a query touches. Clients send DQL — the React apps always do, and the
 *       one legacy screen that did not is no longer used — so a raw statement from a client has no legitimate
 *       source left.</li>
 *   <li><b>The columns in {@link ClientReadDenyList}</b> — sign-in tokens and codes, password hashes, reset
 *       tokens — wherever in a DQL statement they appear. Enforced by an {@link Inspector} that a server module
 *       registers, because doing it properly needs the query compiler, which this module cannot depend on.</li>
 * </ul>
 *
 * <p>It is NOT read authorisation. Bookings, names and health notes stay readable to any client until that
 * exists; this closes the narrower route from reading to impersonating, which everything else about sessions
 * depends on.
 *
 * <h3>Where it is called</h3>
 *
 * <p>From every endpoint through which a client's query arrives — single query, batch and push subscription —
 * and nowhere else. Server code calls the query service directly and never passes through here, so the server
 * can still read its own tables, which it must: signing somebody in means reading their sign-in code. A guard on
 * one endpoint alone would simply be walked round through another.
 *
 * <p>Compiled into the browser too (the endpoints are registered in the GWT entry point), so it uses only the JRE
 * GWT emulates, and has no dependency on the compiler.
 *
 * @author Claude Code
 */
public final class ClientQueryGuard {

    /** Language-specific inspection — in practice, compiling DQL and checking what it touches. */
    @FunctionalInterface
    public interface Inspector {
        /** Why this query must not run for a client, or null when it may. Must not throw. */
        String refusalReason(QueryArgument argument);

        /**
         * The server-supplied names this statement will need once compiled under {@code scopeToken}, or null
         * when the inspector cannot say.
         *
         * <p>Exists because a data scope condition is injected by the compiler and appears nowhere in the
         * client's statement text, so the text test {@code ServerCallerParameters} used to rely on cannot see
         * the terms it carries — see that class. The compiled statement does know: its parameter names are
         * the ones it will actually bind, the injected condition's included.
         *
         * <p>Default null so an inspector that knows nothing of scopes is unaffected, and so a failure to
         * answer costs precision rather than correctness: the caller attaches everything instead.
         */
        default String[] serverCallerNamesNeeded(QueryArgument argument, Object scopeToken) {
            return null;
        }
    }

    /**
     * Asks the registered inspector which server-supplied names a statement needs, or null when nothing is
     * registered or it cannot say.
     *
     * <p>Swallows a throw for the same reason {@link #decide} does not trust an inspector: one that fails has
     * not answered. Here that is not a refusal though — an unanswered question means the caller falls back to
     * attaching every reserved name, which is the conservative direction.
     */
    public static String[] serverCallerNamesNeeded(QueryArgument argument, Object scopeToken) {
        Inspector i = inspector;
        if (i == null)
            return null;
        try {
            return i.serverCallerNamesNeeded(argument, scopeToken);
        } catch (Throwable e) {
            return null;
        }
    }

    /** Refusal messages returned to the client. Deliberately short and saying nothing about the schema. */
    public static final String RAW_SQL_REFUSED = "A client query must be DQL";
    public static final String UNCHECKABLE_REFUSED = "This query cannot be checked, so it was not run";
    public static final String SERVER_PARAMETER_REFUSED = "A client query cannot supply a server-supplied parameter";

    private static volatile Inspector inspector;

    /** Query shapes already reported, so a client retrying one refused query logs one line, not thousands. */
    private static final Set<String> REPORTED = new HashSet<>();
    private static final int MAX_REPORTED = 500;

    private ClientQueryGuard() {}

    /** Installs the inspector that enforces {@link ClientReadDenyList}. Last registration wins. */
    public static void registerInspector(Inspector inspector) {
        ClientQueryGuard.inspector = inspector;
    }

    private static volatile boolean readsWithoutPolicyAllowed;
    private static volatile boolean noPolicyReported;

    /**
     * Declares that this application has no client read rules at all, so a client DQL read with no read policy
     * registered may run. Without this call such a read is REFUSED.
     *
     * <p>The default is the other way round because of how the rules arrive: an application registers its read
     * policy from a boot job, and a job that never runs — its plugin missing from the executable, which a
     * hand-maintained module list makes easy — leaves no trace but this registry being empty. "Nothing is
     * registered" then meant "every client may read everything", on a server that otherwise booted and served
     * normally. (A job that runs and THROWS now stops the server; this is the case that boot check cannot see.)
     * An application with nothing to protect says so here, explicitly, from the same place it would otherwise
     * have registered a policy.
     */
    public static void allowClientReadsWithoutPolicy() {
        readsWithoutPolicyAllowed = true;
    }

    /** Why this client query must not run, or null when it may. */
    public static String refusalReason(QueryArgument argument) {
        String refusal = decide(argument);
        if (refusal != null)
            report(argument, refusal);
        return refusal;
    }

    private static String decide(QueryArgument argument) {
        if (argument == null)
            return UNCHECKABLE_REFUSED;
        // The caller's own values (CALLER_PERSON and its kin) are the server's to supply. The endpoint appends
        // them after whatever names the client sent, and the binding takes the FIRST value with a given name, so a
        // client naming one itself would have its value bound in place of the server's: reading as somebody else
        // the day a read rule trusts the term. Refused for every statement, not only those that name a caller term,
        // because the check that decides whether to attach is a text test the client controls.
        if (ServerCallerParameters.suppliesServerName(argument.getParameterNames()))
            return SERVER_PARAMETER_REFUSED;
        if (argument.getLanguage() == null) {
            // Refused here, before any inspector is consulted — so if anyone is watching client reads, this is
            // the only place they can hear about this one. It is worth hearing: a client still sending raw SQL
            // is exactly the traffic that "how much can the inventory not describe" is measuring, and an
            // inventory silently missing it would describe a client's traffic as tidier than it is.
            if (ClientReadInspectionRegistry.isInspectingRead())
                ClientReadInspectionRegistry.notifyUndescribableStatement(argument.getStatement());
            return RAW_SQL_REFUSED;
        }
        // No read policy, and the application has not said it needs none: refused. See
        // allowClientReadsWithoutPolicy for why silence is no longer consent.
        if (!readsWithoutPolicyAllowed && !ProtectedEntityReadRegistry.hasPolicy()) {
            if (!noPolicyReported) {
                noPolicyReported = true;
                Console.log("🛑 No client read policy is registered — REFUSING every client read. The job that"
                            + " registers it did not run (is its plugin in this executable?). An application with"
                            + " no read rules calls ClientQueryGuard.allowClientReadsWithoutPolicy().");
            }
            return UNCHECKABLE_REFUSED;
        }
        Inspector i = inspector;
        if (i == null)
            // Fail CLOSED once something has been declared secret: a deployment that says a column must never
            // reach a client, but has nothing able to check for it, must refuse rather than quietly let it
            // through. With nothing declared there is nothing to enforce, and DQL runs as it always has.
            return ClientReadDenyList.isEmpty() ? null : UNCHECKABLE_REFUSED;
        try {
            return i.refusalReason(argument);
        } catch (Throwable e) {
            // An inspector that throws has not said yes. Refusing costs the client one query; allowing would
            // cost the one thing this exists to protect.
            Console.log("⚠️ Client query inspector failed — refusing the query: " + e);
            return UNCHECKABLE_REFUSED;
        }
    }

    /**
     * One line per query SHAPE, with string and number literals masked. The shape is what identifies which
     * screen sent it — the thing an operator needs if a legitimate one turns out to have been refused — while
     * a literal is where an email address or a name would be, and those do not belong in a log.
     */
    private static void report(QueryArgument argument, String refusal) {
        try {
            reportOrThrow(argument, refusal);
        } catch (Throwable t) {
            // Throwable, not Exception: what went wrong here once was a StackOverflowError, which an
            // Exception catch would have let through. A refusal that cannot be logged is still a refusal —
            // refusalReason() must return it rather than fail on the way out, or a query the guard decided to
            // stop would leave by the error path instead of the refused one.
            Console.log("⚠️ Could not log a refused client query (" + refusal + "): " + t);
        }
    }

    private static void reportOrThrow(QueryArgument argument, String refusal) {
        String statement = argument == null ? null : argument.getStatement();
        String shape = statement == null ? "(none)" : maskLiterals(statement);
        synchronized (REPORTED) {
            if (REPORTED.size() >= MAX_REPORTED || !REPORTED.add(shape))
                return;
        }
        Console.log("🛡 Refused a client query (" + refusal + "): " + shape);
    }

    /** The shape a refused query is logged as: tables and columns kept, string and number literals masked. */
    public static String maskLiterals(String statement) {
        String masked = maskStringLiterals(statement)
            .replaceAll("\\b\\d+(?:\\.\\d+)?\\b", "?")
            .replaceAll("\\s+", " ")
            .trim();
        return masked.length() > 200 ? masked.substring(0, 200) + "…" : masked;
    }

    /**
     * Replaces every string literal with {@code '?'}, keeping everything around it.
     *
     * <h3>Why this is a scanner and not a regular expression</h3>
     *
     * <p>It was a regex until 2026-12-03, and the regex was wrong twice over. First it knew SQL's {@code ''}
     * doubling, which DQL does not have — {@code ExpressionLexer.flex} defines
     * {@code StringSingleQuoteCharacter = [^\r\n'\\]}, has no {@code ''} rule in any of its three string
     * states, and makes {@code "\\'"} a rule in all of them — so {@code a='jean\'SECRET'} is ONE literal to
     * the lexer and was three tokens to the regex: it masked {@code 'jean\'} and left SECRET in the line.
     *
     * <p>Teaching it the escape fixed that case and introduced two worse ones, both measured rather than
     * argued:
     *
     * <ul>
     *   <li><b>It became quadratic.</b> Possessive quantifiers stop backtracking WITHIN one attempt, which
     *       is what the old comment's probes measured; they do nothing about the engine restarting the
     *       attempt at the next position. An escape alternative lets one attempt run to end-of-string before
     *       failing, and an unterminated literal of {@code \'} pairs offers a fresh start position every two
     *       characters. 64 KB of that cost 7.5 seconds against the old regex's 1 ms — from any client that
     *       can open the socket, on the refusal path, and BEFORE the {@code REPORTED} dedup, which caps log
     *       lines and not work. {@link #report} catches Throwable, which covers the StackOverflowError the
     *       old comment was about; a CPU burn is not thrown.</li>
     *   <li><b>It masked LESS than before</b> on input that is not valid DQL — which is the whole population
     *       these log paths exist for, both of them reached only when a statement was refused or did not
     *       compile. {@code path = 'C:\' and email = 'bob@example.org'} masked to
     *       {@code path = '?'bob@example.org'}: the address survived, where the regex that knew nothing
     *       about escapes had masked it.</li>
     * </ul>
     *
     * <p><b>The second one is not a bug in the pattern, it is an ambiguity in the input.</b> DQL says the
     * backslash in {@code 'C:\'} escapes the quote and the literal continues; SQL says the literal ends
     * there. For text that parsed as neither — which is what arrives here — nothing can say which was meant,
     * and a regex has to pick one and leak under the other reading.
     *
     * <p>So this scans twice, once honouring the escape and once blind to it, and masks the UNION: a
     * character is emitted only where BOTH readings agree it is outside a literal. Safe by construction
     * rather than by cleverness, and it cannot regress the way a pattern can, because nothing that is inside
     * a literal under any reading of the input is ever emitted. For a well-formed statement the two readings
     * are identical — no backslash, no disagreement — so the usual output is exactly what it was.
     *
     * <p>Linear, single pass per reading, no recursion and no backtracking, so the failure the old comment
     * was written about cannot come back in any form. Plain char loops and a StringBuilder: this class
     * compiles into the browser.
     */
    private static String maskStringLiterals(String statement) {
        int n = statement.length();
        boolean[] honouringEscapes = literalContent(statement, true);
        boolean[] blindToEscapes = literalContent(statement, false);
        StringBuilder out = new StringBuilder(n);
        int i = 0;
        while (i < n) {
            if (!honouringEscapes[i] && !blindToEscapes[i]) {
                out.append(statement.charAt(i++));
                continue;
            }
            // A masked run always opens on the quote that started the earlier of the two readings' literals.
            char quote = statement.charAt(i);
            if (quote != '\'' && quote != '"' && quote != '`')
                quote = '\'';
            out.append(quote).append('?').append(quote);
            while (i < n && (honouringEscapes[i] || blindToEscapes[i]))
                i++;
        }
        return out.toString();
    }

    /**
     * Marks every character belonging to a string literal — its delimiters included — under one reading of
     * the backslash.
     *
     * <p>An unterminated literal runs to the end of the input and is marked all the way, so a truncated or
     * malformed statement loses its tail rather than publishing it. A line terminator ends the literal
     * without consuming it, because the lexer refuses a literal that spans a line: whatever follows is
     * scanned afresh, and a quote in it opens a new literal. Both of those choices mask more, never less,
     * which is the only direction that is safe to be wrong in here.
     */
    private static boolean[] literalContent(String statement, boolean honourEscapes) {
        int n = statement.length();
        boolean[] inLiteral = new boolean[n];
        int i = 0;
        while (i < n) {
            char c = statement.charAt(i);
            if (c != '\'' && c != '"' && c != '`') {
                i++;
                continue;
            }
            int start = i++;
            while (i < n) {
                char d = statement.charAt(i);
                if (honourEscapes && d == '\\') {
                    i += 2; // the escaped character is content whatever it is, the delimiter included
                    continue;
                }
                if (d == c) {
                    i++;
                    break;
                }
                if (d == '\n' || d == '\r')
                    break;
                i++;
            }
            for (int k = start; k < Math.min(i, n); k++)
                inLiteral[k] = true;
        }
        return inLiteral;
    }
}
