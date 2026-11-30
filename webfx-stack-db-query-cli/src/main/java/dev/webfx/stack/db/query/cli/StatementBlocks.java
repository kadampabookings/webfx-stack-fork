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
        if (!trimmed.isEmpty())
            blocks.add(new Block(from, to, trimmed));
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
