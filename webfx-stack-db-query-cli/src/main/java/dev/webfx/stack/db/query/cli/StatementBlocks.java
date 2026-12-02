package dev.webfx.stack.db.query.cli;

import java.util.ArrayList;
import java.util.List;

/**
 * An editor holding several statements, and which one the caret is in.
 *
 * <h3>Why blank lines, and not semicolons</h3>
 *
 * <p>DQL statements do not end in anything. A tool that split on semicolons would be inventing a
 * terminator the language does not have, and would then have to explain why one is required here and
 * refused by the server. A blank line is what somebody types between two statements anyway — it is how
 * the first person to hit this had already separated theirs — so it is what separates them.
 *
 * <p>A trailing semicolon is tolerated on the way out, because fingers trained on other tools add one and
 * the alternative is a parse error about a character the operator cannot see the harm in.
 *
 * <h3>Why a caret rather than "run everything"</h3>
 *
 * <p>Running everything means deciding what to show when the answers disagree in shape, and deciding what
 * to do when the third one is refused — neither of which a read-scope tool should be improvising. Running
 * the one the caret is in is what the people who asked for this already expect, and it leaves the other
 * statements where they are: a scratchpad of things to try next, which is most of what the box is for.
 *
 * @author Claude Code
 */
public final class StatementBlocks {

    private StatementBlocks() {
    }

    /**
     * One statement in the editor's text.
     *
     * @param start  index of its first character in the whole text
     * @param end    index just past its last character
     * @param text   the statement itself, trimmed, with any trailing semicolon removed
     */
    public record Block(int start, int end, String text) {
    }

    /** Every statement in the text, in order. Empty when there is nothing but blank lines. */
    public static List<Block> all(String text) {
        List<Block> blocks = new ArrayList<>();
        if (text == null)
            return blocks;
        int index = 0, blockStart = -1;
        while (index <= text.length()) {
            int lineEnd = text.indexOf('\n', index);
            if (lineEnd < 0)
                lineEnd = text.length();
            boolean blank = text.substring(index, lineEnd).isBlank();
            if (blank) {
                if (blockStart >= 0) {
                    add(blocks, text, blockStart, index);
                    blockStart = -1;
                }
            } else if (blockStart < 0) {
                blockStart = index;
            }
            if (lineEnd == text.length())
                break;
            index = lineEnd + 1;
        }
        if (blockStart >= 0)
            add(blocks, text, blockStart, text.length());
        return blocks;
    }

    private static void add(List<Block> blocks, String text, int from, int to) {
        String body = text.substring(from, to);
        String trimmed = body.strip();
        while (trimmed.endsWith(";"))
            trimmed = trimmed.substring(0, trimmed.length() - 1).strip();
        // A block of nothing but comments is NOT a statement. The lexer answers one with no tokens at
        // all, so sending it earns a parse error about line 1 naming nothing the operator typed -- and
        // in a selection of several it would take a tab of its own to say so.
        if (!trimmed.isEmpty() && !DqlComments.isOnlyComments(trimmed))
            blocks.add(new Block(from, to, trimmed));
    }

    /**
     * Where a caret sits inside its OWN statement — the frame the server reports errors in.
     *
     * <p>This is the whole reason the method exists, and it is not obvious from the outside. The window
     * does not send the editor's text; it sends ONE block, stripped. So a parser refusing with "line 3,
     * column 9" is counting within that block, and the third line of a block that begins at the editor's
     * fifth line is the editor's seventh. Reading the error against the editor's own line numbers sends
     * you to a line with nothing wrong on it.
     *
     * <p>Columns match the editor's on every line but the FIRST: {@code strip()} takes the leading
     * whitespace off the block as a whole, which can only shorten line one.
     *
     * <p>Bounded by the statement's BODY, not by its span. A block runs to the start of the blank line
     * that ended it, so a caret resting on that blank line is inside the span while being visibly past
     * the text — and clamping it gave "line 1, column 65" for a caret the editor was drawing on line 2.
     * Answering nothing there is the honest result, and the caller then shows the editor's numbering
     * alone. The check caught this; the first version of this method did not.
     *
     * @return null when there is no block, or the caret is not on the statement's own text
     */
    public static TextOffsets.Position positionIn(String text, Block block, int caret) {
        if (text == null || block == null)
            return null;
        int bodyStart = bodyStart(text, block);
        int bodyEnd = bodyStart + block.text().length();   // one past the last character, which is a place
        if (caret < bodyStart || caret > bodyEnd)
            return null;
        return TextOffsets.positionOf(block.text(), caret - bodyStart);
    }

    /** The first character of the block's own text, past the whitespace {@code strip()} removed. */
    private static int bodyStart(String text, Block block) {
        int index = block.start();
        while (index < block.end() && Character.isWhitespace(text.charAt(index)))
            index++;
        return index;
    }

    /**
     * Where the caret is, in the editor's numbering and — when they differ — in the statement's.
     *
     * <p>Both, because the two frames are both needed and neither is enough. The editor's is what somebody
     * reads off the screen and what moves the caret; the statement's is what a refusal names. Saying only
     * the first makes an error message unfindable, and saying only the second makes the readout disagree
     * with the box it sits under.
     *
     * <p>The second half appears only when it says something new. One statement at the top of the box
     * numbers its lines the same way the editor does, and a readout that repeated itself there would be
     * noise in the common case to serve the uncommon one.
     *
     * <p>A caret on a blank line BETWEEN statements gets the editor half alone. {@link #at} answers with
     * the statement above — correctly, since that is the one Run would run — but the caret is not in it,
     * so naming a line within it would be pointing at a place the caret is not.
     */
    public static String caretDescription(String text, int caret) {
        TextOffsets.Position editor = TextOffsets.positionOf(text, caret);
        String where = "Ln " + editor.line() + ", Col " + editor.column();
        Block block = at(text, caret);
        TextOffsets.Position inStatement = positionIn(text, block, caret);
        if (inStatement == null || inStatement.equals(editor))
            return where;
        List<Block> blocks = all(text);
        String which = blocks.size() > 1 ? " of statement " + (blocks.indexOf(block) + 1)
                                         : " of the statement";
        return where + "  ·  line " + inStatement.line() + ", column " + inStatement.column() + which;
    }

    /**
     * The statement the caret is in, or the nearest one when it sits on a blank line between two.
     *
     * <p>Nearest means the one ABOVE. Somebody who has just finished typing a statement and pressed
     * return is past its end, not at the start of the next one — and the statement they just wrote is the
     * one they mean. Only a caret before the very first statement looks forward instead.
     *
     * @return null when the text holds no statement at all
     */
    public static Block at(String text, int caret) {
        List<Block> blocks = all(text);
        if (blocks.isEmpty())
            return null;
        Block best = null;
        for (Block block : blocks) {
            if (caret >= block.start() && caret <= block.end())
                return block;
            if (block.end() < caret)
                best = block;              // keep the last one that ended before the caret
        }
        return best != null ? best : blocks.get(0);
    }
}
