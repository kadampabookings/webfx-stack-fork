package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.orm.domainmodel.DomainClass;
import dev.webfx.stack.orm.expression.parser.javacup.ExpressionSymbols;
import dev.webfx.stack.orm.expression.parser.jflex.ExpressionLexer;
import java_cup.runtime.Symbol;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Which stretches of a line of DQL are reserved words, entity classes and entity fields — the three
 * colours, decided without a parse.
 *
 * <h3>Why the lexer and not the parser</h3>
 *
 * <p>An editor colours text that is <b>usually invalid</b>, because the typist is in the middle of a word.
 * The parser needs a complete statement and throws otherwise, so colour would appear only in the rare
 * moments a statement already parses, and vanish on the next keystroke. The lexer emits tokens regardless,
 * and it is the <i>same</i> lexer the server compiles with, so a keyword added to {@code
 * ExpressionLexer.flex} is coloured here the day it is added.
 *
 * <h3>How a reserved word is recognised</h3>
 *
 * <p>Not from a list kept here — a second list of keywords is a list that drifts. A token is a reserved
 * word when it <b>looks like a word and the lexer did not call it an {@link ExpressionSymbols#IDENTIFIER}</b>.
 * That inverts the maintenance: every keyword rule in the .flex produces some other symbol, so all of them
 * qualify automatically, and only {@code IDENTIFIER} is named in this file.
 *
 * <p>Two consequences worth knowing, both the language's and not this class's:
 *
 * <ul>
 *   <li><b>Keywords are lower case.</b> The .flex matches {@code "select"}, not {@code [Ss][Ee]...}, so
 *       {@code SELECT} lexes as an identifier and is NOT coloured as a keyword. The colouring shows that
 *       rather than papering over it. ({@code group by} and {@code order by} are the exceptions — their
 *       macros are case-insensitive — and each arrives as ONE token covering the inner space.)</li>
 *   <li><b>A keyword inside a string stays plain</b>, because the lexer consumes string bodies in a state
 *       and never emits their contents as tokens.</li>
 * </ul>
 *
 * <h3>What is deliberately approximate</h3>
 *
 * <p>A field is coloured when its name is a field of SOME class, not of the class actually in scope.
 * Knowing that {@code name} in {@code from Organization} is Organization's would need the from-clause and
 * its aliases, which is the parser again, with the "only when valid" problem above. So {@code name} is
 * coloured wherever it appears. Over-colouring a real field name is a far smaller cost than colour that
 * disappears while you type.
 *
 * @author Claude Code
 */
public final class DqlColouring {

    /** The colours. Everything else is left plain, which is the absence of a span, not a kind. */
    public enum Kind { KEYWORD, CLASS, FIELD, PARAMETER }

    /** A half-open range of the line, {@code [start, end)}, and what it is. */
    public record Span(int start, int end, Kind kind) {
    }

    /**
     * The names worth colouring, read once from the domain model.
     *
     * <p>Only {@link dev.webfx.stack.orm.domainmodel.DomainField#getName()} is ever asked.
     * {@code getType()} must NOT be — it parses the field's expression on first touch, and the legacy
     * {@code listing_*} fields on {@code Document} no longer parse, printing a stack trace per field.
     * See {@link DomainModelDescription#typeName}, which documents the 3,356-line flood that discovered it.
     */
    public record Vocabulary(Set<String> classNames, Set<String> fieldNames) {

        /** What a window with no domain model loaded colours: keywords only. */
        public static final Vocabulary EMPTY = new Vocabulary(Set.of(), Set.of());

        /** Reads the model, and fails to EMPTY rather than stopping a window from opening. */
        public static Vocabulary of(Object dataSourceId) {
            try {
                List<DomainClass> classes = DomainModelDescription.classes(dataSourceId);
                if (classes.isEmpty())
                    return EMPTY;
                Set<String> classNames = new HashSet<>(), fieldNames = new HashSet<>();
                for (DomainClass domainClass : classes) {
                    classNames.add(domainClass.getName());
                    domainClass.getFields().forEach(f -> fieldNames.add(f.getName()));
                }
                return new Vocabulary(classNames, fieldNames);
            } catch (RuntimeException e) {
                return EMPTY;
            }
        }
    }

    private DqlColouring() {
    }

    /**
     * The spans to colour in ONE line, in ascending order and never overlapping.
     *
     * <p>Per line, not per statement, because that is the unit a {@code SyntaxDecorator} asks for and
     * because DQL tokens do not span lines — a string literal may not contain a line terminator. (A
     * {@code /* *}{@code / } comment may, and its later lines are coloured as if they were code. Accepted:
     * the statements this editor holds are a few lines long.)
     *
     * <p><b>Never throws.</b> The lexer raises {@link Error} — not an exception — on an unknown character,
     * which {@code ~} and {@code #} are, and a half-typed line is full of them. Whatever was lexed before
     * the failure is kept and the rest of the line stays plain, so colour degrades as you type instead of
     * disappearing. Catching {@code Exception} here would let an {@link Error} off the FX thread; the
     * {@code Throwable} is also what absorbs {@code next_token()}'s checked {@link java.io.IOException},
     * which a {@link StringReader} cannot raise but the signature still declares.
     */
    public static List<Span> spans(String line, Vocabulary vocabulary) {
        List<Span> spans = new ArrayList<>();
        if (line == null || line.isEmpty())
            return spans;
        Vocabulary words = vocabulary == null ? Vocabulary.EMPTY : vocabulary;
        List<Token> tokens = lex(line);
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            Token next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            if (next != null && isParameter(token, next)) {
                // The marker and its name are one thing on screen, so they are one span.
                spans.add(new Span(token.start(), next.end(), Kind.PARAMETER));
                i++;   // and the name is the parameter's, not a field that happens to share its spelling
                continue;
            }
            Kind kind = kindOf(token.sym(), token.text(), words);
            if (kind != null)
                spans.add(new Span(token.start(), token.end(), kind));
        }
        return spans;
    }

    /** One token, with where it sits in the line. */
    private record Token(int sym, int start, int end, String text) {
    }

    /**
     * The line's tokens, in order and inside the line. <b>Never throws</b> — see {@link #spans}.
     *
     * <p>A {@code STRING} arrives at the position of its CLOSING quote with length 1, because the lexer
     * gathers the body in a state. That cannot be coloured and cannot be trusted to be in order either,
     * so anything that would overlap its predecessor or leave the line is dropped here rather than
     * reaching the caller.
     */
    private static List<Token> lex(String line) {
        List<Token> tokens = new ArrayList<>();
        ExpressionLexer lexer = new ExpressionLexer(new StringReader(line));
        int consumedTo = 0;
        try {
            Symbol symbol;
            while ((symbol = lexer.next_token()) != null && symbol.sym != ExpressionSymbols.EOF) {
                int start = symbol.right;              // the column the match started at (%column in the .flex)
                int end = start + lexer.yylength();
                if (start < consumedTo || end > line.length() || start < 0 || end <= start)
                    continue;
                tokens.add(new Token(symbol.sym, start, end, lexer.yytext()));
                consumedTo = end;
            }
        } catch (Throwable ignoredSoColourDegradesInsteadOfVanishing) {
            // Deliberately Throwable: "Illegal character <~>" is an Error.
        }
        return tokens;
    }

    /**
     * Whether a marker and the token after it are one parameter — {@code $1}, {@code :name}, {@code ?name}.
     *
     * <h3>Why nothing has to be excluded by hand</h3>
     *
     * <p>The three things that look like parameters and are not come apart on their own, which was worth
     * checking against the lexer rather than assuming:
     *
     * <ul>
     *   <li><b>A cast.</b> {@code price::text} produces a single {@code DOUBLE_COLON}, never a
     *       {@code COLON}, so there is no marker to pair.</li>
     *   <li><b>The outer-join operator.</b> {@code a ?. b} produces {@code QUESTION_DOT}, likewise.</li>
     *   <li><b>A ternary.</b> {@code a ? b : c} does produce a {@code QUESTION} and a {@code COLON}, and
     *       is separated only by ADJACENCY: its {@code ?} ends at column 10 while {@code b} starts at 11,
     *       whereas {@code ?b} ends and starts at the same column. That is the whole of the rule, and the
     *       reason it is stated in positions rather than in characters.</li>
     * </ul>
     *
     * <p>A name inside a string literal never arrives either, since the lexer emits no tokens for string
     * bodies — so {@code ':notaparam'} is plain without anything here saying so.
     *
     * <p>{@code $} takes a NUMBER and nothing else: positions are the only thing DQL numbers that way, and
     * {@code $foo} is not a parameter in any spelling.
     */
    private static boolean isParameter(Token marker, Token name) {
        if (name.start() != marker.end())          // glued, or it is not a parameter
            return false;
        return switch (marker.sym()) {
            case ExpressionSymbols.DOLLAR -> name.sym() == ExpressionSymbols.NUMBER;
            case ExpressionSymbols.COLON, ExpressionSymbols.QUESTION ->
                name.sym() == ExpressionSymbols.IDENTIFIER;
            default -> false;
        };
    }

    private static Kind kindOf(int symbolType, String text, Vocabulary words) {
        if (text == null || text.isEmpty())
            return null;
        char first = text.charAt(0);
        if (!Character.isLetter(first) && first != '_')     // numbers, operators, the lone STRING quote
            return null;
        if (symbolType != ExpressionSymbols.IDENTIFIER)     // the lexer knew it by name: it is reserved
            return Kind.KEYWORD;
        if (words.classNames().contains(text))
            return Kind.CLASS;
        if (words.fieldNames().contains(text))
            return Kind.FIELD;
        return null;
    }
}
