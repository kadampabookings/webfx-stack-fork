package dev.webfx.stack.db.query.cli;

import java.util.ArrayList;
import java.util.List;

/**
 * Where the comments are in a piece of DQL, so the editor can colour them and the client can keep them
 * off the wire.
 *
 * <h3>DQL's comments are Java's, plus SQL's where it cannot be arithmetic</h3>
 *
 * <p>{@code //} to end of line and {@code /* *}{@code /} around anything, both ignored by
 * {@code ExpressionLexer} — the macros are declared in its {@code .flex}.
 *
 * <p>{@code --} joined them in December 2026, <b>but only with clear space in front of it and a space
 * or a line break after</b>. It cannot simply be claimed, because in DQL it is also two minus signs:
 * {@code 1--2} parses, and means 3. PostgreSQL resolves that collision by letting the comment always
 * win, which makes {@code price--discount} silently become {@code price} and takes the rest of the
 * select list with it — measured, and no error either time. An expression language that prices
 * bookings must not do that quietly, so {@code a--b} and {@code a --b} keep their arithmetic here and
 * only {@code -- note} and {@code x -- note} are comments. {@code --count} stays two minus signs, so
 * the terminal's option-shaped words still fail loudly instead of vanishing.
 *
 * <p>The audit that preceded it: zero occurrences in the domain model snapshot, zero in ~9,350 stored
 * expressions on staging ({@code filter}'s seven clause columns, {@code option.visible_condition},
 * {@code letter.document_condition}, {@code bracket_pattern}, {@code authorization_rule.rule}), and
 * none among the DQL-shaped string literals in the source. The restriction is what makes the gap that
 * audit could not cover — production rows staging has never seen — unable to matter.
 *
 * <p><b>This scanner and the {@code .flex} must agree.</b> One decides what is blanked before sending,
 * the other what is parsed; a comment only one of them sees is either a note in the server's query log
 * or a statement that means two different things in two places.
 *
 * <h3>Why the client strips what the server would ignore anyway</h3>
 *
 * <p>Not for correctness — comments were tried in every position, leading, trailing, mid-statement and
 * spanning lines, and every one produced the same tokens as the statement without them. For privacy.
 * {@code LocalQueryServiceProvider} logs {@code "Query: " + queryString} for every query, and its own
 * comment says that on the server this IS the query log. A comment is free text somebody writes while
 * looking at member records — "checking the Smith booking" is exactly the note people make — and sending
 * it puts that text in an aggregated log that no anonymiser reaches, to no purpose, since the server
 * discards the comment the moment it has logged it.
 *
 * <h3>Where the stripping happens</h3>
 *
 * <p><b>At the send, for every door.</b> {@link DqlRunner#argumentFor} and
 * {@link DqlSubmitRunner#argumentFor} blank what they are given, so a statement reaches the server
 * stripped however it was typed — at a terminal prompt, in the window's editor, or in a batched write.
 * The window blanks earlier as well, because it shows and records what it will send; that earlier pass
 * is not what protects the log, and blanking is idempotent, so the two cost nothing together.
 *
 * <p>It was not always both. Until December 2026 only the window blanked, and {@code KbsCli} handed the
 * runner the text exactly as typed, so the same note reached the query log or did not depending only on
 * which door it came through. The gap was older than {@code --} — it had always been true of
 * {@code //} — and admitting {@code --} is what made it worth closing: a comment syntax an operator
 * already uses in psql is one they will actually write.
 *
 * <p><b>Blanking before paging, not after.</b> {@link DqlRunner#paged} blanks before it appends, which
 * is a correctness matter rather than a privacy one. {@code "select 1 -- a note"} with a limit appended
 * is {@code "select 1 -- a note limit 10"}: the clause lands inside the comment, the server reads no
 * limit at all, and every row comes back. Blanking at the send alone would not have saved it — it would
 * have blanked the appended clause too.
 *
 * <h3>Blanked, never deleted</h3>
 *
 * <p>{@link #blank} replaces a comment's characters with spaces and leaves its line breaks alone, so the
 * text sent is the same shape as the text on screen. That is what keeps a server's "Error in line 3,
 * column 9" pointing at line 3 column 9 of the statement the operator is looking at. Deleting the
 * comments would shift every line after them and quietly make that message a lie.
 *
 * @author Claude Code
 */
public final class DqlComments {

    /** A half-open range {@code [start, end)} of commented text. */
    public record Range(int start, int end) {
    }

    private DqlComments() {
    }

    /**
     * Every comment in the text, in order and never overlapping.
     *
     * <p>String literals are skipped whole, so {@code 'a//b'} holds no comment — the lexer treats a
     * quote as entering a state and so does this. All three of DQL's quotes count, and a backslash
     * escapes the next character inside them, which is what the {@code .flex} says.
     *
     * <p>An unterminated {@code /*} runs to the end of the text rather than being ignored: that is what
     * the lexer does with it, and a half-typed comment should grey out as it is written rather than
     * after the closing mark arrives.
     */
    public static List<Range> rangesIn(String text) {
        return rangesIn(text, false);
    }

    /**
     * The comments in a piece of text that may BEGIN inside an open block comment.
     *
     * <p>Which a line of a document can, and that is the whole reason this overload exists. An editor
     * colours a paragraph at a time; the second and third lines of a {@code /* *}{@code /} contain no
     * comment mark of their own, so scanned alone they are indistinguishable from code and were drawn
     * as code. The caller says whether the text it is handing over started inside one, and
     * {@link #endsInsideBlockComment} is how it works that out.
     */
    public static List<Range> rangesIn(String text, boolean startInsideBlock) {
        return scan(text, startInsideBlock).ranges();
    }

    /**
     * Whether a block comment opened in this text is still open at the end of it.
     *
     * <p>Asked of everything ABOVE a line, to decide how that line begins.
     */
    public static boolean endsInsideBlockComment(String text) {
        return scan(text, false).openBlock();
    }

    /** What a scan found, and how it left things for whatever comes next. */
    private record Scan(List<Range> ranges, boolean openBlock) {
    }

    private static Scan scan(String text, boolean startInsideBlock) {
        List<Range> ranges = new ArrayList<>();
        if (text == null)
            return new Scan(ranges, startInsideBlock);
        int index = 0, length = text.length();
        if (startInsideBlock) {
            // Everything up to the close belongs to a comment that began before this text did.
            int close = text.indexOf("*/");
            if (close < 0) {
                if (length > 0)
                    ranges.add(new Range(0, length));
                return new Scan(ranges, true);
            }
            ranges.add(new Range(0, close + 2));
            index = close + 2;
        }
        while (index < length) {
            char c = text.charAt(index);
            if (c == '\'' || c == '"' || c == '`') {
                index = endOfLiteral(text, index, c);
                continue;
            }
            // SQL'S COMMENT, on exactly the terms the lexer admits it -- see ExpressionLexer.flex's
            // DashComment. Both ends have to be checked because "--" is also two minus signs: "a--b"
            // and "a --b" are arithmetic and must stay that way, so a comment needs clear space before
            // the marker and a space or a line break after it. These two must not drift apart: this
            // scanner decides what is BLANKED before sending, and the lexer decides what is parsed, so
            // a comment this missed would travel to the server's query log carrying whatever note
            // somebody wrote while looking at member records.
            if (c == '-' && index + 2 < length && text.charAt(index + 1) == '-'
                && clearBefore(text, index) && spaceOrBreak(text.charAt(index + 2))) {
                int end = index;
                while (end < length && text.charAt(end) != '\n' && text.charAt(end) != '\r')
                    end++;
                ranges.add(new Range(index, end));
                index = end;
                continue;
            }
            if (c == '/' && index + 1 < length) {
                char next = text.charAt(index + 1);
                if (next == '/') {
                    int end = index;
                    while (end < length && text.charAt(end) != '\n' && text.charAt(end) != '\r')
                        end++;
                    ranges.add(new Range(index, end));
                    index = end;
                    continue;
                }
                if (next == '*') {
                    int close = text.indexOf("*/", index + 2);
                    if (close < 0) {
                        // Unterminated: it runs to the end of this text AND past it, which is what the
                        // caller needs to know to colour the line below.
                        ranges.add(new Range(index, length));
                        return new Scan(ranges, true);
                    }
                    ranges.add(new Range(index, close + 2));
                    index = close + 2;
                    continue;
                }
            }
            index++;
        }
        return new Scan(ranges, false);
    }

    /** Nothing but a line start or whitespace in front of the marker, so it cannot be subtraction. */
    private static boolean clearBefore(String text, int index) {
        if (index == 0)
            return true;                    // the start of the text is a line start: the lexer's ^
        return spaceOrBreak(text.charAt(index - 1));
    }

    private static boolean spaceOrBreak(char c) {
        return c == ' ' || c == '\t' || c == '\f' || c == '\n' || c == '\r';
    }

    /** One past the closing quote, or the end of the line a literal was left open on. */
    private static int endOfLiteral(String text, int start, char quote) {
        int index = start + 1, length = text.length();
        while (index < length) {
            char c = text.charAt(index);
            if (c == '\\') {
                index += 2;                 // whatever follows is escaped, the closing quote included
                continue;
            }
            if (c == quote)
                return index + 1;
            if (c == '\n' || c == '\r')
                return index;               // the lexer forbids a line break inside a literal
            index++;
        }
        return length;
    }

    /**
     * The same text with every comment replaced by spaces — same length, same lines, same columns.
     *
     * <p>Returns the text itself when there is nothing to blank, so the common case allocates nothing.
     */
    public static String blank(String text) {
        List<Range> ranges = rangesIn(text);
        if (ranges.isEmpty())
            return text;
        char[] characters = text.toCharArray();
        for (Range range : ranges)
            for (int i = range.start(); i < range.end(); i++)
                if (characters[i] != '\n' && characters[i] != '\r')
                    characters[i] = ' ';
        return new String(characters);
    }

    /**
     * Whether there is nothing here but comments and space.
     *
     * <p>Such a block is not a statement and must never be sent: the lexer answers it with no tokens at
     * all, and the parser refuses an empty statement with a message about line 1 that names nothing the
     * operator typed.
     */
    public static boolean isOnlyComments(String text) {
        return text == null || blank(text).isBlank();
    }
}
