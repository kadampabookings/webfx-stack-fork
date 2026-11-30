package dev.webfx.stack.db.query.cli;

import java.util.List;

/**
 * That the statement under the caret is the one the operator meant.
 *
 * <p>Worth checking in full because getting it slightly wrong is worse than not having it: running a
 * statement the operator did not point at, against a real server, as a named caller, is precisely the
 * class of surprise this tool exists to avoid. The edge cases — a caret on a blank line, at the very end,
 * before the first word — are where that happens.
 *
 * @author Claude Code
 */
public final class StatementBlocksCheck {

    private static int pass, fail;

    private static final String TWO =
        "select name from Organization limit 20\n"
        + "\n"
        + "select firstName, lastName from Person\n";

    public static void main(String[] args) {
        section("Splitting on blank lines");
        check("two statements", StatementBlocks.all(TWO).size() == 2);
        check("the first is whole",
              "select name from Organization limit 20".equals(StatementBlocks.all(TWO).get(0).text()));
        check("the second too",
              "select firstName, lastName from Person".equals(StatementBlocks.all(TWO).get(1).text()));
        check("a statement spanning lines stays one",
              StatementBlocks.all("select name\nfrom Organization\nlimit 20").size() == 1);
        check("and keeps its newlines",
              StatementBlocks.all("select name\nfrom Organization").get(0).text()
                  .equals("select name\nfrom Organization"));
        check("several blank lines separate just the same",
              StatementBlocks.all("select 1 from A\n\n\n\nselect 2 from B").size() == 2);
        check("a line of spaces counts as blank",
              StatementBlocks.all("select 1 from A\n   \nselect 2 from B").size() == 2);

        section("Nothing to run");
        check("empty text has no statement", StatementBlocks.all("").isEmpty());
        check("nor does whitespace", StatementBlocks.all("  \n\n  \n").isEmpty());
        check("nor does null", StatementBlocks.all(null).isEmpty());
        check("and 'at' says so too", StatementBlocks.at("   \n  ", 2) == null);

        section("A trailing semicolon is tolerated, not required");
        check("one is dropped", "select 1 from A".equals(StatementBlocks.all("select 1 from A;").get(0).text()));
        check("with trailing space too",
              "select 1 from A".equals(StatementBlocks.all("select 1 from A ;  ").get(0).text()));
        check("a semicolon inside a string is left alone",
              StatementBlocks.all("select 'a;b' from A").get(0).text().contains("'a;b'"));

        section("Which one the caret is in");
        int secondStart = TWO.indexOf("select firstName");
        check("caret at the very start picks the first",
              StatementBlocks.at(TWO, 0).text().startsWith("select name"));
        check("caret inside the first picks the first",
              StatementBlocks.at(TWO, 10).text().startsWith("select name"));
        check("caret at the end of the first picks the first",
              StatementBlocks.at(TWO, TWO.indexOf('\n')).text().startsWith("select name"));
        check("caret inside the second picks the second",
              StatementBlocks.at(TWO, secondStart + 8).text().startsWith("select firstName"));
        check("caret at the very end picks the second",
              StatementBlocks.at(TWO, TWO.length()).text().startsWith("select firstName"));

        section("A caret on the blank line between them looks UP, not down");
        // Somebody who has just finished a statement and pressed return is past its end rather than at the
        // start of the next: the one they just wrote is the one they mean.
        int blankLine = TWO.indexOf('\n') + 1;
        check("it picks the statement above",
              StatementBlocks.at(TWO, blankLine).text().startsWith("select name"));

        section("But a caret before everything looks DOWN");
        String leading = "\n\nselect 1 from A";
        check("because there is nothing above to mean",
              StatementBlocks.at(leading, 0).text().equals("select 1 from A"));

        section("One statement behaves exactly as before");
        String one = "select name from Organization";
        List<StatementBlocks.Block> blocks = StatementBlocks.all(one);
        check("one block", blocks.size() == 1);
        check("whatever the caret is doing", StatementBlocks.at(one, 0).text().equals(one)
                                             && StatementBlocks.at(one, one.length()).text().equals(one));

        System.out.println();
        System.out.println("StatementBlocksCheck: " + pass + " passed, " + fail + " failed");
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
