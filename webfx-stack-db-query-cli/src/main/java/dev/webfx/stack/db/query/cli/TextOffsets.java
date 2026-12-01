package dev.webfx.stack.db.query.cli;

/**
 * Where a (paragraph, offset) position lands in the flat text — the arithmetic between a rich-text
 * control and everything in this package that counts characters from the start.
 *
 * <h3>Why this is not inlined at the call site</h3>
 *
 * <p>{@link StatementBlocks#at(String, int)} decides WHICH statement a keystroke runs. A rich-text control
 * reports its caret as a paragraph index plus an offset within that paragraph, while {@code at} wants one
 * number counted from the start of the text, and the conversion is a loop with a line separator in it —
 * which is to say, an off-by-one waiting to happen. Getting it wrong does not look like a crash: it looks
 * like the tool running the statement above or below the one the caret is in, against a real database.
 * So it is one function, in the package that owns the counting, with its own cases.
 *
 * @author Claude Code
 */
public final class TextOffsets {

    private TextOffsets() {
    }

    /**
     * The index into {@code text} of the character at paragraph {@code index}, offset {@code offset}.
     *
     * <p>Paragraphs are the stretches between {@code '\n'}. Both coordinates are clamped rather than
     * rejected: a caret arriving from a control mid-edit may name a position the text has not caught up
     * with, and a clamp there costs a character while an exception costs the window.
     */
    public static int flatOffset(String text, int index, int offset) {
        if (text == null || text.isEmpty() || index < 0)
            return 0;
        int start = 0;
        for (int paragraph = 0; paragraph < index; paragraph++) {
            int newline = text.indexOf('\n', start);
            if (newline < 0)
                return text.length();            // asked for a paragraph past the end
            start = newline + 1;
        }
        int end = text.indexOf('\n', start);
        if (end < 0)
            end = text.length();
        int wanted = start + Math.max(0, offset);
        return Math.min(wanted, end);            // never past this paragraph's own end
    }

    /** The text between two (paragraph, offset) positions, in either order, or "" when they coincide. */
    public static String between(String text, int indexA, int offsetA, int indexB, int offsetB) {
        if (text == null || text.isEmpty())
            return "";
        int a = flatOffset(text, indexA, offsetA);
        int b = flatOffset(text, indexB, offsetB);
        return a == b ? "" : text.substring(Math.min(a, b), Math.max(a, b));
    }
}
