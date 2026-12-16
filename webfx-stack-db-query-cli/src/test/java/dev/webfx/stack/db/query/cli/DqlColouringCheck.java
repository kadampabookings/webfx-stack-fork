package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.db.query.cli.DqlColouring.Kind;
import dev.webfx.stack.db.query.cli.DqlColouring.Span;
import dev.webfx.stack.db.query.cli.DqlColouring.Vocabulary;

import java.util.List;
import java.util.Set;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * That the three colours land on the right characters, and that half-typed DQL never throws.
 *
 * <h3>Why the assertions are masks</h3>
 *
 * <p>A list of {@code Span(7, 11, FIELD)} is unreadable and unreviewable: nobody can see from it whether the
 * range is off by one at either end, which is the whole failure mode. So each case asserts a MASK printed
 * under the line — {@code K} keyword, {@code C} class, {@code F} field, {@code .} plain — which can be read
 * against the source text character by character and is wrong in an obvious way when it is wrong.
 *
 * <h3>What is pinned here deliberately</h3>
 *
 * <ul>
 *   <li><b>{@code order by} is one span over both words and the space.</b> The .flex matches it as a single
 *       token; an implementation that coloured only {@code order} would still look plausible on screen.</li>
 *   <li><b>{@code SELECT} is not a keyword.</b> DQL's keyword rules are lower case, so upper case lexes as
 *       an identifier. Pinned so that nobody "fixes" the colouring by lower-casing before lexing, which
 *       would make the editor claim an upper-case statement is valid DQL when the parser will reject it.</li>
 *   <li><b>Nothing inside a string literal is coloured</b>, keyword spellings included.</li>
 *   <li><b>A line the lexer cannot finish still colours what came before the failure</b>, and does not
 *       throw. The lexer raises {@link Error} on an unknown character, so this is the case that would take
 *       the FX thread down rather than merely look wrong.</li>
 * </ul>
 *
 * @author Claude Code
 */
public class DqlColouringCheck {

    /** Classes and fields a KBS model really has, so the cases read like statements somebody would type. */
    private static final Vocabulary VOCABULARY = new Vocabulary(
        Set.of("Organization", "Document", "Person"),
        Set.of("name", "email", "price", "country", "id"));

    /** The colouring of {@code line}, one character per character of the line. */
    private static String mask(String line, Vocabulary vocabulary) {
        char[] out = new char[line.length()];
        for (int i = 0; i < out.length; i++)      // spaces kept as spaces so the mask lines up under the text,
            out[i] = line.charAt(i) == ' ' ? ' ' : '.';   // which is what makes an off-by-one visible
        for (Span span : DqlColouring.spans(line, vocabulary)) {
            char c = switch (span.kind()) {
                case KEYWORD -> 'K';
                case CLASS -> 'C';
                case FIELD -> 'F';
                case PARAMETER -> 'P';
                case COMMENT -> '#';
            };
            for (int i = span.start(); i < span.end(); i++)
                out[i] = c;
        }
        return new String(out);
    }

    private static void colours(String what, String line, String expected) {
        String actual = mask(line, VOCABULARY);
        boolean ok = actual.equals(expected);
        check(what, ok);
        if (!ok) {
            System.out.println("         line: " + line);
            System.out.println("       wanted: " + expected);
            System.out.println("          got: " + actual);
        }
    }

    public static void main(String[] args) {

        section("the three colours:");
        colours("keywords, a class and fields in one statement",
                "select name,country.name from Organization",
                "KKKKKK FFFF.FFFFFFF.FFFF KKKK CCCCCCCCCCCC");
        colours("a class is coloured as a class, not as a field",
                "from Document",
                "KKKK CCCCCCCC");
        colours("a word that is neither stays plain",
                "select wibble from Person",
                "KKKKKK ...... KKKK CCCCCC");

        section("what the lexer decides, not a list kept here:");
        colours("order by is ONE span, over both words and the space",
                "order by name",
                "KKKKKKKK FFFF");
        colours("group by likewise",
                "group by id",
                "KKKKKKKK FF");
        colours("true, false and null are reserved, not identifiers",
                "where id is null",
                "KKKKK FF KK KKKK");
        colours("SELECT in upper case is NOT a keyword in DQL",
                "SELECT name FROM Person",
                "...... FFFF .... CCCCCC");

        section("strings and numbers:");
        colours("a string literal is left plain",
                "where email = 'someone@example.org'",
                "KKKKK FFFFF . .....................");
        colours("and a keyword spelled inside one is still plain",
                "where name = 'select from where'",
                "KKKKK FFFF . ....... .... ......");
        colours("numbers are not coloured",
                "limit 20",
                "KKKKK ..");

        section("parameters, in all three spellings:");
        colours("a positional $n",
                "where id = $1",
                "KKKKK FF . PP");
        colours("a named :one",
                "where a = :one",
                "KKKKK . . PPPP");
        colours("a named ?one, the KBS2 spelling",
                "where a = ?one",
                "KKKKK . . PPPP");
        colours("the marker and its name are ONE span, not two",
                "where a=:p and b=?q and c=$3",
                "KKKKK ..PP KKK ..PP KKK ..PP");
        colours("a parameter named after a field is a PARAMETER, not that field",
                "where :name = 1",
                "KKKKK PPPPP . .");

        section("the three things that look like parameters and are not:");
        colours("a :: cast is not a :parameter",
                "where price::text = 'x'",
                "KKKKK FFFFF...... . ...");
        colours("the ?. operator is not a ?parameter",
                "where a ?. b = 3",
                "KKKKK . .. . . .");
        colours("a ternary's ? and : are separated only by the space after them",
                "select a ? b : c from X",
                "KKKKKK . . . . . KKKK .");
        colours("a lone marker with a gap is not a parameter",
                "where a = : b",
                "KKKKK . . . .");
        colours("$ takes a number, so $foo is not one",
                "where a = $foo",
                "KKKKK . . ....");
        colours("and a name inside a string never was",
                "where name = ':notaparam'",
                "KKKKK FFFF . ............");

        section("half-typed DQL — the cases that must not throw:");
        colours("a word being typed is simply not a keyword yet",
                "select na",
                "KKKKKK ..");
        colours("an unknown character stops the colouring, it does not lose it",
                "select id from Document where price ~ 3",
                "KKKKKK FF KKKK CCCCCCCC KKKKK FFFFF . .");
        colours("an unterminated string keeps what came before it",
                "where name = 'unterminat",
                "KKKKK FFFF . ...........");
        boolean threw = false;
        try {
            DqlColouring.spans("select # from ~ where", VOCABULARY);
            DqlColouring.spans("'''", VOCABULARY);
            DqlColouring.spans("\\q", VOCABULARY);
        } catch (Throwable t) {
            threw = true;
        }
        check("a line of pure nonsense returns instead of throwing", !threw);

        section("edges:");
        check("a null line gives no spans", DqlColouring.spans(null, VOCABULARY).isEmpty());
        check("an empty line gives no spans", DqlColouring.spans("", VOCABULARY).isEmpty());
        check("a null vocabulary is treated as empty, not as a crash",
              !DqlColouring.spans("select name", null).isEmpty());
        colours("every span is inside the line",
                "select id from Person",
                "KKKKKK FF KKKK CCCCCC");

        section("the vocabulary's reach:");
        String line = "select name from Organization";
        String withModel = mask(line, VOCABULARY);
        String withoutModel = mask(line, Vocabulary.EMPTY);
        check("with no domain model, keywords still colour",
              withoutModel.equals("KKKKKK .... KKKK ............"));
        check("and the class and field colours are exactly what the model adds",
              withModel.equals("KKKKKK FFFF KKKK CCCCCCCCCCCC") && !withModel.equals(withoutModel));

        section("spans are ordered and disjoint, which the control requires:");
        List<Span> spans = DqlColouring.spans("select name,country.name from Organization order by id", VOCABULARY);
        boolean ordered = true;
        int previousEnd = 0;
        for (Span s : spans) {
            if (s.start() < previousEnd || s.end() <= s.start())
                ordered = false;
            previousEnd = s.end();
        }
        check("ascending, non-overlapping, non-empty (" + spans.size() + " spans)", ordered && !spans.isEmpty());

        section("comments, which the lexer never sees:");
        // spans() blanks them before lexing, so what these pin is that the blanking kept every column --
        // a comment that shifted the code beside it would mis-colour the rest of the line.
        colours("a trailing comment leaves the code before it alone",
                "select name // a note",
                "KKKKKK FFFF #########");
        colours("a whole line of it is nothing else",
                "// select name from Organization",
                "################################");
        colours("one between two words leaves both",
                "select /* why */ name",
                "KKKKKK ######### FFFF");
        // The one that would be wrong if the scanner read characters instead of tracking state.
        colours("and a comment mark inside a string is still string",
                "select 'a//b' from Organization",
                "KKKKKK ...... KKKK CCCCCCCCCCCC");

        // SQL'S COMMENT, which the editor has to grey or the operator is told nothing about why the
        // rest of the line stopped mattering. The pair below is the whole rule in two lines: the same
        // characters are a comment with space around them and subtraction without.
        colours("-- with space around it greys the rest of the line",
                "select name -- a note",
                "KKKKKK FFFF #########");
        // What matters here is the absence of '#': not one character of a--b is greyed, so the editor
        // never suggests that half the line has stopped counting. ('.' is simply "no span" -- 'a' and
        // 'b' are not in this check's vocabulary, so they earn no colour of their own either way.)
        colours("but a--b is arithmetic, and not one character of it greys",
                "select a--b",
                "KKKKKK ....");

        System.exit(report("DqlColouringCheck"));
    }
}
