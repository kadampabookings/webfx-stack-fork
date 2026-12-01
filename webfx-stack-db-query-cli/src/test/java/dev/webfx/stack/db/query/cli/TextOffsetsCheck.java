package dev.webfx.stack.db.query.cli;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * That a caret reported as (paragraph, offset) lands on the character a reader would point at.
 *
 * <p>The failure this guards is quiet: {@link StatementBlocks#at(String, int)} picks the statement to run
 * from a flat offset, so an arithmetic slip runs the statement above or below the caret against a real
 * database and reports a row count for it, with nothing on screen saying the wrong one went.
 *
 * @author Claude Code
 */
public class TextOffsetsCheck {

    public static void main(String[] args) {
        String one = "select 1";
        String three = "select 1\nselect 2\nselect 3";
        //              0123456 7 8                     '\n' at 8, paragraph 1 starts at 9

        section("a single paragraph:");
        check("offset 0 is the start", TextOffsets.flatOffset(one, 0, 0) == 0);
        check("an offset inside lands there", TextOffsets.flatOffset(one, 0, 7) == 7);
        check("the end of the paragraph is its length", TextOffsets.flatOffset(one, 0, 8) == 8);

        section("later paragraphs — where the separator is counted:");
        check("paragraph 1 starts after the newline", TextOffsets.flatOffset(three, 1, 0) == 9);
        check("paragraph 2 starts after the second", TextOffsets.flatOffset(three, 2, 0) == 18);
        check("an offset within paragraph 2 adds on", TextOffsets.flatOffset(three, 2, 7) == 25);
        check("and the very last character is reachable",
              TextOffsets.flatOffset(three, 2, 8) == three.length());

        section("the clamps, which exist so a stale caret costs a character and not the window:");
        check("a paragraph past the end gives the end", TextOffsets.flatOffset(three, 99, 0) == three.length());
        check("an offset past a paragraph stops at its end", TextOffsets.flatOffset(three, 0, 99) == 8);
        check("which is BEFORE the newline, not after it", TextOffsets.flatOffset(three, 0, 99) == 8
              && three.charAt(8) == '\n');
        check("a negative paragraph gives 0", TextOffsets.flatOffset(three, -1, 5) == 0);
        check("a negative offset gives the paragraph start", TextOffsets.flatOffset(three, 1, -5) == 9);
        check("null text gives 0", TextOffsets.flatOffset(null, 2, 2) == 0);
        check("empty text gives 0", TextOffsets.flatOffset("", 2, 2) == 0);

        section("the selection it is used for:");
        check("a selection inside one paragraph",
              TextOffsets.between(three, 0, 0, 0, 6).equals("select"));
        check("a selection spanning paragraphs keeps the newline",
              TextOffsets.between(three, 0, 7, 1, 8).equals("1\nselect 2"));
        check("the two ends may arrive in either order",
              TextOffsets.between(three, 1, 8, 0, 7).equals("1\nselect 2"));
        check("a collapsed selection is empty, not a character",
              TextOffsets.between(three, 1, 3, 1, 3).isEmpty());
        check("and selecting everything gives everything back",
              TextOffsets.between(three, 0, 0, 2, 8).equals(three));

        section("what StatementBlocks then does with it — the reason this exists:");
        // BLANK LINES separate statements here, not newlines — so a pad with three of them has a blank
        // paragraph between each. Asserting "contains" rather than "equals" would pass on a text that
        // was one single block, which is exactly what the first draft of this check did.
        String pad = "select 1\n\nselect 2\n\nselect 3";
        check("the pad really does hold three statements", StatementBlocks.all(pad).size() == 3);
        StatementBlocks.Block second = StatementBlocks.at(pad, TextOffsets.flatOffset(pad, 2, 2));
        check("a caret in paragraph 2 chooses exactly the second statement",
              second != null && second.text().equals("select 2"));
        StatementBlocks.Block third = StatementBlocks.at(pad, TextOffsets.flatOffset(pad, 4, 2));
        check("and a caret in paragraph 4 chooses exactly the third",
              third != null && third.text().equals("select 3"));
        StatementBlocks.Block first = StatementBlocks.at(pad, TextOffsets.flatOffset(pad, 0, 2));
        check("while the first paragraph still chooses the first",
              first != null && first.text().equals("select 1"));

        System.exit(report("TextOffsetsCheck"));
    }
}
