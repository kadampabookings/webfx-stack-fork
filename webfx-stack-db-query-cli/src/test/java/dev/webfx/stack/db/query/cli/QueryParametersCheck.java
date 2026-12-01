package dev.webfx.stack.db.query.cli;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * That a statement's {@code $n} placeholders are counted for what they are, and typed values stay scalars.
 *
 * <h3>Why this is worth a check at all</h3>
 *
 * <p>Both failures here are silent. A miscount sends the server a different number of parameters than the
 * statement has placeholders — too many and the extra are ignored or refused, too few and a placeholder
 * binds nothing — and a GAP binds every later value onto the wrong placeholder, which produces a query
 * that runs, returns rows, and answers about something else. Nothing on screen would say so, which is the
 * one kind of wrong answer this tool exists to prevent.
 *
 * <p>The coercion half is the other: a parameter is a raw scalar and the server coerces nothing, so an id
 * sent as a string does not match an id column.
 *
 * @author Claude Code
 */
public final class QueryParametersCheck {

    /** The one label of a statement's single named parameter, as {@code of} would show it. */
    private static String labelled(String dql, String name) {
        return new QueryParameters.Found(0, java.util.List.of(name),
                                         QueryParameters.labelsFor(dql, java.util.List.of(name)),
                                         true, null).label(0);
    }

    public static void main(String[] args) {
        section("Counting what is there");
        check("none is none", QueryParameters.count("select id from Document") == 0);
        check("one", QueryParameters.count("select id from Document where event=$1") == 1);
        check("two", QueryParameters.count("select id from Document where event=$1 and ref=$2") == 2);
        check("repeated placeholders are one value, not two",
              QueryParameters.count("select id from Document where event=$1 or series=$1") == 1);
        check("order of appearance does not decide the count",
              QueryParameters.count("select id from Document where ref=$2 and event=$1") == 2);
        check("two digits are one placeholder, not two",
              QueryParameters.used("where a=$12").contains(12));
        check("and $1 is not read out of $12",
              !QueryParameters.used("where a=$12").contains(1));

        section("A '$' inside a quoted string is text, not a placeholder");
        // The failure this prevents: twenty boxes in the dialog, and a statement sent with one placeholder
        // and twenty parameters.
        check("a price in a literal is ignored",
              QueryParameters.count("select id from Document where note = 'costs $20'") == 0);
        check("and does not hide a real one after it",
              QueryParameters.count("select id from Document where note = 'costs $20' and event = $1") == 1);
        check("SQL's doubled quote keeps the scanner inside the string",
              QueryParameters.count("select id from Document where note = 'it''s $20'") == 0);
        check("and the statement after such a literal is still read",
              QueryParameters.count("select id from Document where note = 'it''s $20' and event=$1") == 1);
        check("a colon-time inside a literal is no trouble either",
              QueryParameters.count("where t = '12:30' and event=$1") == 1);

        section("Gaps are refused, with the reason");
        check("1 then 2 is fine", QueryParameters.problem("where a=$1 and b=$2") == null);
        check("no placeholders at all is fine", QueryParameters.problem("select 1") == null);
        check("a repeat is not a gap", QueryParameters.problem("where a=$1 and b=$1") == null);
        String gap = QueryParameters.problem("where a=$1 and b=$3");
        check("1 then 3 is refused", gap != null);
        check("and names the one that is missing", gap.contains("$2"));
        check("and says why it matters rather than only that it is wrong",
              gap.contains("positional"));
        String zero = QueryParameters.problem("where a=$0");
        check("$0 is refused, since they start at $1", zero != null);
        check("and says where they start", zero.contains("$1"));

        section("A typed value stays the scalar the server expects");
        // An id sent as "1963" fails server-side rather than matching, which is why this is not cosmetic.
        check("an id becomes a number", QueryParameters.asValue("1963") instanceof Integer);
        check("a big one becomes a long", QueryParameters.asValue("9999999999") instanceof Long);
        check("surrounding spaces do not stop that",
              Integer.valueOf(1963).equals(QueryParameters.asValue("  1963  ")));
        check("a word stays a string", "wrong".equals(QueryParameters.asValue("wrong")));
        // UNTRIMMED on purpose, and the terminal has always done this: a string parameter is sent as typed,
        // because trimming it would be this tool deciding that a trailing space was not meant.
        check("a string keeps the spaces it was given", "  a b  ".equals(QueryParameters.asValue("  a b  ")));
        check("something that merely starts with digits is a string",
              "1963x".equals(QueryParameters.asValue("1963x")));
        check("and nothing at all is nothing", QueryParameters.asValue(null) == null);

        section("Nothing throws on the shapes an operator actually types");
        check("an empty statement", QueryParameters.count("") == 0);
        check("a null statement", QueryParameters.count(null) == 0);
        check("a bare dollar is not a placeholder", QueryParameters.count("select '$' from x") == 0);
        check("a dollar at the very end", QueryParameters.count("select 1 where a=$") == 0);
        check("an unclosed string does not run off the end",
              QueryParameters.count("where note = 'unclosed $1") == 0);
        check("a number too long to be an index is left out rather than guessed at",
              QueryParameters.count("where a=$99999999999999999999") == 0);

        section("What a statement asks for, when no model is loaded to parse it");
        // THE FALLBACK, which is what this harness exercises: no platform boot here, so no domain model,
        // so of() cannot compile and answers from the scan instead. That path has to keep working, because
        // it is also what the window gets for a statement somebody is halfway through typing -- a parse
        // failure must not make the dialog unavailable, and the server stays the judge of validity.
        QueryParameters.Found found = QueryParameters.of("no-such-data-source",
                                                         "select id from Document where event=$1 and ref=$2");
        check("it answers rather than throwing", found != null);
        check("from the scan, and says so", !found.fromParser());
        check("with the count the scan found", found.count() == 2);
        check("and nothing named, since the scan cannot see names", !found.isNamed());
        check("a gap is still refused through of()",
              QueryParameters.of("no-such-data-source", "where a=$1 and b=$3").problem() != null);
        check("a null statement does not throw either",
              QueryParameters.of("no-such-data-source", null).count() == 0);

        section("What each value is called on screen");
        // Never a number standing in for a name: a dialog row reading '$1' for a '?event' parameter would
        // be this window renaming the operator's own statement back at them.
        check("positional values are labelled as the statement wrote them",
              "$1".equals(found.label(0)) && "$2".equals(found.label(1)));
        QueryParameters.Found named = new QueryParameters.Found(
            0, java.util.List.of("event", "ref"), java.util.List.of(":event", "?ref"), true, null);
        // IN THE SPELLING THE STATEMENT USED. DQL takes ':name' and '?name' for the same parameter, and the
        // first version printed every one as '?name' -- so a statement written ':fa' came back labelled
        // '?fa', which is this window renaming the operator's own work back at them.
        check("and so are named ones, each as it was written",
              ":event".equals(named.label(0)) && "?ref".equals(named.label(1)));
        check("a named statement counts its names", named.count() == 2);
        check("and knows it is named", named.isNamed());

        section("Which spelling a name was written with");
        // Display only -- the NAME is what travels -- but wrong here means a dialog contradicting the
        // statement printed directly above it.
        check("a colon name is shown with its colon",
              ":fa".equals(labelled("select id from Person where frontendAccount=:fa", "fa")));
        check("a question-mark name keeps its question mark",
              "?fa".equals(labelled("select id from Person where frontendAccount=?fa", "fa")));
        // The two things that must not be read as a parameter, both of which appear in real statements.
        // BOTH WRITTEN SO THE WRONG ANSWER DIFFERS FROM THE FALLBACK -- the first version of these asserted
        // the fallback spelling, which is what a broken guard would also produce, so they passed either way.
        check("a '::' cast is not a name: the real one is found instead",
              "?text".equals(labelled("select id from Person where a = b::text and c = ?text", "text")));
        check("and '?.' is the outer-join operator, not a parameter",
              ":name".equals(labelled("select venue?.name from Event where x = :name", "name")));
        check("a colon inside a literal is text",
              ":t".equals(labelled("select id from Event where note = 'at 12:t' and a=$1", "t")));
        check("a longer name is not matched by a shorter one",
              ":fa".equals(labelled("select id from Person where frontendAccount=:faculty or x=:fa", "fa")));
        check("neither spelling present falls back to KBS3's preferred ':'",
              ":missing".equals(labelled("select id from Person", "missing")));

        System.exit(report("QueryParametersCheck"));
    }
}
