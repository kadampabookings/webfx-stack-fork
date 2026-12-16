package dev.webfx.stack.db.query.cli;

/**
 * That comments are found where they are, left alone where they are not, and never shift a line.
 *
 * <h3>Why each of these</h3>
 *
 * <p>The blanking feeds three things that all break differently. The editor colours what this finds, so
 * a miss shows as code in grey or a comment in blue. The parameter scanner runs on the blanked text, so
 * a {@code :} inside a comment would otherwise be read as a named parameter and open a dialog asking for
 * it. And the server is sent the blanked text, so a comment that slipped through would land in the query
 * log — which is the whole reason any of this strips rather than trusting the lexer to ignore it.
 *
 * <p><b>Probed by deletion</b>, all five restored afterwards. Skipping string literals, the backslash
 * escape inside one, the unterminated-block fallback, the clause in {@code blank} that spares line
 * breaks, and the ability to begin a scan inside a block — each removal failed the checks that name it,
 * the literal skip taking four of them down including one in {@code DqlColouringCheck}.
 *
 * @author Claude Code
 */
public class DqlCommentsCheck {

    static int pass, fail;

    public static void main(String[] args) {

        section("Both of DQL's comments, wherever they sit");
        check("to the end of a line", blanked("select 1 // a note").equals("select 1          "));
        check("a whole line of it", DqlComments.isOnlyComments("   // nothing else   "));
        check("between two clauses",
              blanked("select 1 /* a note */ from A").equals("select 1              from A"));
        // Asserted by PROPERTY, not by a hand-counted run of spaces: the first two attempts at this
        // line were off by one in the padding, which fails the check while the code is right and teaches
        // nothing. What matters is that the shape survives and the prose does not.
        String spanning = "select 1 /* a\nnote */ from A";
        String spannedOut = blanked(spanning);
        check("one that spans lines keeps its length",
              spannedOut.length() == spanning.length());
        check("and its line break, in the same place",
              spannedOut.indexOf('\n') == spanning.indexOf('\n'));
        check("with the code either side of it intact",
              spannedOut.startsWith("select 1 ") && spannedOut.endsWith(" from A"));
        check("and nothing of the comment left",
              !spannedOut.contains("note") && !spannedOut.contains("/*"));

        section("-- became a comment in December 2026, and this section used to say it had not");
        // It read "-- is NOT a comment, which is the whole surprise", and it was right until the .flex
        // learned DashComment. Kept as a marker rather than deleted: the surprise ran the other way for
        // years, and anyone reading an old statement needs to know which side of the change it is from.
        // The new rule is checked below; what has NOT changed is that the client decides this for
        // itself rather than trusting the server to ignore what it is sent.
        check("now it is blanked like any other comment",
              blanked("select 1 -- a note").equals("select 1          "));

        section("A quote is a state, so a comment inside one is text");
        check("// in a string is a string",
              blanked("select 'a//b' from A").equals("select 'a//b' from A"));
        check("and /* too", blanked("select 'a/*b' from A").equals("select 'a/*b' from A"));
        check("double quotes are a literal as well",
              blanked("select \"a//b\" from A").equals("select \"a//b\" from A"));
        check("and so is a grave accent",
              blanked("select `a//b` from A").equals("select `a//b` from A"));
        // The .flex escapes with a backslash, so an escaped quote does not end the literal -- without
        // this the scanner would leave the string early and read the rest of it as code.
        check("an escaped quote does not end the literal",
              blanked("select 'it\\'s // here' from A").equals("select 'it\\'s // here' from A"));
        // A literal left open ends at the line break, as the lexer's own character class does -- so the
        // comment on the NEXT line is still found, rather than swallowed by a string that never closed.
        String unclosed = "select 'oops\n// a note";
        String unclosedOut = blanked(unclosed);
        check("an unclosed literal does not eat the next line",
              unclosedOut.startsWith("select 'oops\n") && !unclosedOut.contains("a note")
              && unclosedOut.length() == unclosed.length());

        section("Nothing is ever moved");
        String text = "select count(1) // why\n  from History // and why not\n where id = 1";
        String sent = blanked(text);
        check("the text is exactly as long", sent.length() == text.length());
        check("every line break is where it was",
              sent.chars().filter(c -> c == '\n').count() == 2
              && sent.indexOf('\n') == text.indexOf('\n'));
        check("the code is untouched", sent.contains("select count(1)")
                                       && sent.contains("from History") && sent.contains("where id = 1"));
        check("and none of the prose survives",
              !sent.contains("why") && !sent.contains("not"));

        section("A block of nothing but comments is not a statement");
        check("one line of it", DqlComments.isOnlyComments("// just a note"));
        check("several", DqlComments.isOnlyComments("/* a */\n// b\n   "));
        check("but a comment above a statement is a statement",
              !DqlComments.isOnlyComments("// a note\nselect 1"));
        check("and empty text is nothing either way", DqlComments.isOnlyComments(""));
        check("null is handled rather than thrown at",
              DqlComments.isOnlyComments(null) && DqlComments.rangesIn(null).isEmpty());

        section("A line can begin inside a comment opened above it");
        // The reported bug: the first line of a /* */ greyed and the rest did not, because a decorator
        // works a paragraph at a time and the middle lines carry no mark of their own.
        check("an open block is reported as still open", DqlComments.endsInsideBlockComment("/* a"));
        check("a closed one is not", !DqlComments.endsInsideBlockComment("/* a */"));
        check("and text with no block at all is not",
              !DqlComments.endsInsideBlockComment("select 1 // a note"));
        check("one that opens inside a STRING has not opened at all",
              !DqlComments.endsInsideBlockComment("select '/*' from A"));
        check("a line inside one is comment end to end",
              DqlComments.rangesIn("still a comment", true)
                         .equals(java.util.List.of(new DqlComments.Range(0, 15))));
        check("and the line that closes it is comment up to the mark, code after",
              DqlComments.rangesIn("*/ select 1", true)
                         .equals(java.util.List.of(new DqlComments.Range(0, 2))));
        check("a line that both closes and reopens finds both",
              DqlComments.rangesIn("*/ select 1 /* again", true).size() == 2);
        check("an empty line inside one is still inside it",
              DqlComments.endsInsideBlockComment("/* a\n\nb"));

        section("Text with no comment is handed back untouched");
        String plain = "select name from Organization";
        check("the very same string", DqlComments.blank(plain) == plain);

        section("SQL's comment, admitted only where it cannot be arithmetic");
        check("after a statement", blanked("select 1 -- a note").equals("select 1          "));
        check("on the first line, which is where a note is written",
              blanked("-- a note\nselect 1").equals("         \nselect 1"));
        check("two of them in a row",
              blanked("-- one\n-- two\nselect 1").equals("      \n      \nselect 1"));
        check("a bare marker at the end of a line", blanked("select 1 --\nselect 2")
              .equals("select 1   \nselect 2"));

        section("Arithmetic keeps its minus signs");
        // THE WHOLE POINT OF THE RESTRICTION. PostgreSQL turns a--b into a, silently, and takes the
        // rest of the line with it. Here both stay subtraction, so no stored expression can change
        // meaning on the day this ships -- including one on production that no audit here can see.
        check("touching an operand on both sides", unchanged("select a--b"));
        check("space in front but not after", unchanged("select a --b"));
        // THE CASE THAT NEEDS THE FRONT CHECK, and the one this section did not have until a mutation
        // went looking: with a space only AFTER the marker, the space-after test alone still calls it a
        // comment. "a-- b" is a minus applied to a negative b, and deleting the rest of the line here
        // would be the silent truncation this whole restriction exists to prevent.
        check("space after but not in front", unchanged("select a-- b"));
        check("the spaced form of subtracting a negative", unchanged("select a - -b"));
        check("an option-shaped word stays two minus signs", unchanged("select 1 --count"));
        check("a marker at the very end, with nothing after it", unchanged("select 1 --"));
        check("inside a string literal", unchanged("select '-- not a comment'"));

        section("The scanner and the lexer see the same comments");
        // THEY MUST NOT DRIFT. This scanner decides what is blanked before sending; the .flex decides
        // what is parsed. A comment only the lexer knows is a note travelling to the server's query
        // log; one only the scanner knows is code silently deleted from somebody's statement.
        for (String sample : java.util.List.of(
                "select 1 -- a note", "-- a note\nselect 1", "select a--b", "select a --b",
                "select 1 --count", "select '-- not a comment'", "select 1 // a note", "select a-- b",
                "select /* a */ 1", "select 1 --\nselect 2", "select a - -b")) {
            // Over-blanking: the lexer must read the blanked text exactly as it reads the raw text,
            // so nothing the scanner greyed out was ever code.
            check("the same tokens with the comments blanked: " + sample.replace("\n", "\\n"),
                  tokens(sample).equals(tokens(blanked(sample))));
        }
        // AND THE OTHER DIRECTION, which the comparison above cannot see either. If the LEXER were the
        // more permissive of the two, it would swallow as a comment something the scanner left as code:
        // the text is then unchanged by blanking, so raw and blanked tokenise identically and the check
        // above passes while the two disagree completely. The property that catches it: every "--" still
        // standing after blanking must be two minus signs, which is testable by spacing them apart --
        // "a--b" and "a - -b" are the same statement to a lexer that has kept the restriction, and
        // different to one that has lost it. (No string literals here: spacing a "--" inside one would
        // change the literal itself and fail for a reason that is not drift.)
        for (String sample : java.util.List.of(
                "select 1--2", "select a--b", "select a-- b", "select a --b", "select 1 --count",
                "select 1--2+3", "select a--b -- a note")) {
            String survived = blanked(sample);
            check("every -- left standing is still two minus signs: " + sample,
                  tokens(survived).equals(tokens(survived.replace("--", "- -"))));
        }

        // Under-blanking, which is the privacy half and which the token comparison alone cannot see:
        // a comment the scanner MISSES leaves the text unchanged, and unchanged text tokenises the
        // same way. So the words themselves are looked for in what would be sent.
        check("a note never survives into the text that would be sent",
              !blanked("select 1 -- checking the Smith booking").contains("Smith")
              && !blanked("-- checking the Smith booking\nselect 1").contains("Smith")
              && !blanked("select 1 // checking the Smith booking").contains("Smith"));

        System.out.println();
        System.out.println("DqlCommentsCheck: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    private static String blanked(String text) {
        return DqlComments.blank(text);
    }

    /** Nothing here was treated as a comment. */
    private static boolean unchanged(String text) {
        return DqlComments.blank(text).equals(text);
    }

    /** What the real lexer makes of it, so the scanner can be held against the grammar itself. */
    private static String tokens(String text) {
        try {
            dev.webfx.stack.orm.expression.parser.jflex.ExpressionLexer lexer =
                new dev.webfx.stack.orm.expression.parser.jflex.ExpressionLexer(new java.io.StringReader(text));
            StringBuilder out = new StringBuilder();
            for (java_cup.runtime.Symbol s = lexer.next_token(); s != null && s.sym != 0; s = lexer.next_token())
                out.append(s.sym).append(s.value == null ? "" : "=" + s.value).append(' ');
            return out.toString();
        } catch (Exception refused) {
            return "the lexer refused: " + refused;
        }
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
