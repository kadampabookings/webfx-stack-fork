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
    public enum Kind { KEYWORD, CLASS, FIELD, PARAMETER, COMMENT }

    /** A half-open range of the line, {@code [start, end)}, and what it is. */
    public record Span(int start, int end, Kind kind, String owner) {

        /** A span that resolved against no class: every kind but a scoped FIELD. */
        public Span(int start, int end, Kind kind) {
            this(start, end, kind, null);
        }
    }

    /**
     * The names worth colouring, read once from the domain model.
     *
     * <p>Only {@link dev.webfx.stack.orm.domainmodel.DomainField#getName()} is ever asked.
     * {@code getType()} must NOT be — it parses the field's expression on first touch, and the legacy
     * {@code listing_*} fields on {@code Document} no longer parse, printing a stack trace per field.
     * See {@link DomainModelDescription#typeName}, which documents the 3,356-line flood that discovered it.
     */
    /**
     * What a field name is resolved against, when the statement says which class to resolve it from.
     *
     * <p>An interface rather than the model itself so this class keeps knowing nothing about how a
     * model is loaded, and so a check can hand it three classes it wrote by hand.
     */
    public interface Schema {

        /** Whether that class has a field of that name — the model's own answer, by name. */
        boolean hasField(String className, String fieldName);

        /** The class that field points at, or null when it is not a foreign key (or not a field). */
        String targetOf(String className, String fieldName);
    }

    public record Vocabulary(Set<String> classNames, Set<String> fieldNames, Schema schema) {

        /** Without a schema: every field name in the model, belonging to no class in particular. */
        public Vocabulary(Set<String> classNames, Set<String> fieldNames) {
            this(classNames, fieldNames, null);
        }

        /** What a window with no domain model loaded colours: keywords only. */
        public static final Vocabulary EMPTY = new Vocabulary(Set.of(), Set.of());

        /** Reads the model, and fails to EMPTY rather than stopping a window from opening. */
        public static Vocabulary of(Object dataSourceId) {
            try {
                List<DomainClass> classes = DomainModelDescription.classes(dataSourceId);
                if (classes.isEmpty())
                    return EMPTY;
                Set<String> classNames = new HashSet<>(), fieldNames = new HashSet<>();
                java.util.Map<String, DomainClass> byName = new java.util.HashMap<>();
                for (DomainClass domainClass : classes) {
                    classNames.add(domainClass.getName());
                    byName.put(domainClass.getName(), domainClass);
                    domainClass.getFields().forEach(f -> fieldNames.add(f.getName()));
                }
                // THE MODEL ANSWERS, not a copy of it: getFieldSilently is keyed by the very name DQL
                // writes, and getForeignClass returns null for a field that is not a foreign key rather
                // than throwing -- both confirmed against the real model before this was written.
                return new Vocabulary(classNames, fieldNames, new Schema() {
                    @Override
                    public boolean hasField(String className, String fieldName) {
                        DomainClass owner = byName.get(className);
                        return owner != null && owner.getFieldSilently(fieldName) != null;
                    }

                    @Override
                    public String targetOf(String className, String fieldName) {
                        DomainClass owner = byName.get(className);
                        if (owner == null || owner.getFieldSilently(fieldName) == null)
                            return null;
                        try {
                            DomainClass target = owner.getForeignClass(fieldName);
                            return target == null ? null : target.getName();
                        } catch (RuntimeException notAForeignKey) {
                            return null;
                        }
                    }
                });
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
     * because DQL tokens do not span lines — a string literal may not contain a line terminator. A
     * {@code /* *}{@code / } comment MAY, which is what the three-argument overload is for: the caller
     * says whether the line begins inside one.
     *
     * <p><b>Never throws.</b> The lexer raises {@link Error} — not an exception — on an unknown character,
     * which {@code ~} and {@code #} are, and a half-typed line is full of them. Whatever was lexed before
     * the failure is kept and the rest of the line stays plain, so colour degrades as you type instead of
     * disappearing. Catching {@code Exception} here would let an {@link Error} off the FX thread; the
     * {@code Throwable} is also what absorbs {@code next_token()}'s checked {@link java.io.IOException},
     * which a {@link StringReader} cannot raise but the signature still declares.
     */
    public static List<Span> spans(String line, Vocabulary vocabulary) {
        return spans(line, vocabulary, false);
    }

    /**
     * The same, for a line that may BEGIN inside a block comment left open above it.
     *
     * <p>The caveat the class comment used to carry — "a {@code /* *}{@code /} comment may span lines,
     * and its later lines are coloured as if they were code" — was this parameter missing. A decorator
     * works a paragraph at a time, and the middle lines of a block comment carry no mark of their own,
     * so scanned alone they are indistinguishable from code. The caller decides what came before; here
     * it only has to be told.
     */
    public static List<Span> spans(String line, Vocabulary vocabulary, boolean startsInsideBlockComment) {
        return spans(line, vocabulary, startsInsideBlockComment, null);
    }

    /**
     * The same, with the class this statement's field names belong to — so a name that is NOT one of
     * its fields is left plain instead of coloured as a field of some other class.
     *
     * <p>Without a root class this is the old behaviour exactly: one flat set of every field name in
     * the model, which colours {@code name} on {@code AllocationRule} amber though that class has no
     * such field. With one, the model is asked, hop by hop for a dotted path.
     *
     * <p><b>It only ever demotes, and only when it is sure.</b> Finding the root is lexical (see
     * {@link #rootClassOf}) and gives up at the first sign of a second scope, so the price of an alias
     * or a subquery is the old behaviour, not a wrong one. A field written correctly is never drawn
     * plain: that error would be the window lying about the schema, which is worse than the
     * over-colouring it replaces — the over-colouring is only invisible to someone who already knows
     * the model.
     */
    public static List<Span> spans(String line, Vocabulary vocabulary, boolean startsInsideBlockComment,
                                   String rootClass) {
        List<Span> spans = new ArrayList<>();
        if (line == null || line.isEmpty())
            return spans;
        Vocabulary words = vocabulary == null ? Vocabulary.EMPTY : vocabulary;
        // BLANKED BEFORE LEXING, which is what lets everything below stay as it was. A comment's
        // characters become spaces of the same width, so every token that follows keeps the column it
        // had, and the lexer never sees the comment at all -- it would have ignored it anyway, but a
        // half-typed one is full of characters it raises an Error on.
        List<DqlComments.Range> comments = DqlComments.rangesIn(line, startsInsideBlockComment);
        List<Token> tokens = lex(comments.isEmpty() ? line : blankRanges(line, comments));
        for (int i = 0; i < tokens.size(); i++) {
            Token token = tokens.get(i);
            Token next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            if (next != null && isParameter(token, next)) {
                // The marker and its name are one thing on screen, so they are one span.
                spans.add(new Span(token.start(), next.end(), Kind.PARAMETER));
                i++;   // and the name is the parameter's, not a field that happens to share its spelling
                continue;
            }
            int through = scoped(tokens, i, words, rootClass, spans);
            if (through >= 0) {
                i = through;   // the whole path was judged, dots and all
                continue;
            }
            Kind kind = kindOf(token.sym(), token.text(), words);
            if (kind != null)
                spans.add(new Span(token.start(), token.end(), kind));
        }
        // Added after the tokens and sorted back into place. They cannot overlap one — the lexer was
        // handed a line with the comments blanked out — so one pass of sorting is enough to keep the
        // ascending, non-overlapping order the decorator stitches its segments from.
        for (DqlComments.Range range : comments)
            spans.add(new Span(range.start(), range.end(), Kind.COMMENT));
        spans.sort(java.util.Comparator.comparingInt(Span::start));
        return spans;
    }

    /** The line with the given ranges spaced out, so the lexer sees code in its original columns. */
    private static String blankRanges(String line, List<DqlComments.Range> ranges) {
        char[] characters = line.toCharArray();
        for (DqlComments.Range range : ranges)
            for (int i = range.start(); i < range.end() && i < characters.length; i++)
                characters[i] = ' ';
        return new String(characters);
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

    /**
     * Colours a dotted path from the root class, and says which token it got through.
     *
     * <p>Returns -1 when it does not apply — no root, no schema, not an identifier, or a class name,
     * which {@link #kindOf} is still the one to answer for. Otherwise every step that resolves gets a
     * FIELD span and every step that does not gets NO span, which is what draws it plain.
     *
     * <p>Once a step fails, the rest of the path is plain too and not merely unjudged: the owner is
     * lost, so {@code siteOrd.whatever} cannot be anything. That is the honest answer rather than a
     * cautious one — a path hanging off a name the class does not have is wrong at every hop.
     */
    private static int scoped(List<Token> tokens, int at, Vocabulary words, String rootClass,
                              List<Span> spans) {
        if (rootClass == null || words.schema() == null)
            return -1;
        Token head = tokens.get(at);
        if (head.sym() != ExpressionSymbols.IDENTIFIER || words.classNames().contains(head.text()))
            return -1;
        return walk(tokens, at, rootClass, words, spans);
    }

    /**
     * One path from {@code owner}, hop by hop, DESCENDING INTO a {@code .( … )} group.
     *
     * <p>The group is why this is a walk and not a list. It used to collect {@code a.b.c} into a list
     * first and resolve the hops afterwards, which cannot express {@code country.(name,
     * continent.name)}: at {@code country.} it wanted a name and found {@code (}, so it stopped there
     * and every name inside the parentheses was left to be resolved against the statement's ROOT class
     * instead of against Country.
     *
     * <p><b>That misdrew quietly, which is the part worth remembering.</b> In
     * {@code select country.(name, continent.name) from Organization} the {@code name} came out amber
     * — correctly coloured, and for the wrong reason: Organization has a {@code name} of its own, so
     * it resolved by coincidence. The span said {@code of Organization} while the operator read it as
     * Country's. {@code continent} had no such twin, so it went plain, and a field written correctly
     * drawn plain is this colourer telling the operator the schema disagrees with them when it does
     * not — the one error {@link #spans} says it must never make. Swapping the two items inside the
     * group moved the plain one, which is how it was pinned down: not the comma, the parenthesis.
     *
     * @return the index of the last token judged — the closing parenthesis where a group was entered
     */
    private static int walk(List<Token> tokens, int at, String owner, Vocabulary words,
                            List<Span> spans) {
        String reached = hop(tokens.get(at), owner, words, spans);
        int last = at;
        while (last + 2 < tokens.size() && ".".equals(tokens.get(last + 1).text())) {
            Token after = tokens.get(last + 2);
            if (after.sym() == ExpressionSymbols.IDENTIFIER) {
                reached = hop(after, reached, words, spans);
                last += 2;
                continue;
            }
            if ("(".equals(after.text())) {
                // A GROUP WITH NO CLOSE IS NOT YET A GROUP. Entering one anyway means hunting for a
                // `)` that is not there, which consumes the rest of the line -- `from` stops being a
                // keyword and the class after it stops being a class, in the state somebody is in for
                // every keystroke of typing one. Left alone, the fragment is coloured by the ordinary
                // flat rules exactly as it was before any of this, and the line past it is untouched.
                int close = closeOf(tokens, last + 2);
                if (close < 0)
                    break;
                return group(tokens, last + 2, close, reached, words, spans);
            }
            break;
        }
        return last;
    }

    /**
     * One hop: its span, and the class it lands on.
     *
     * <p>Null where it does not resolve, and null travels: once a step fails the owner is lost, so the
     * rest of the path is plain too and not merely unjudged. A path hanging off a name the class does
     * not have is wrong at every hop.
     */
    private static String hop(Token step, String owner, Vocabulary words, List<Span> spans) {
        if (owner == null || !words.schema().hasField(owner, step.text()))
            return null;
        // THE OWNER TRAVELS WITH THE SPAN, which is the whole reason this knows it: the caller
        // can then ask about THIS field of THIS class -- a column denied on an otherwise
        // readable class, say -- which `name` alone could never identify.
        spans.add(new Span(step.start(), step.end(), Kind.FIELD, owner));
        return words.schema().targetOf(owner, step.text());
    }

    /**
     * Every item of {@code a.( x, y.z )}, each resolved from the class {@code a} reached.
     *
     * <p>Items are not separated here and the comma is never looked at: every identifier inside is a
     * path from the same owner, so walking each one in turn is the whole rule. Nesting falls out of
     * it, because an item that is itself a group is walked by {@link #walk} and comes back with its
     * own closing parenthesis already behind it.
     *
     * <p>An identifier that is not a field of the owner -- a function's name, say -- simply does not
     * resolve and is drawn plain, which is what it was before anything here looked at it.
     *
     * @return the index of the matching close
     */
    private static int group(List<Token> tokens, int open, int close, String owner, Vocabulary words,
                             List<Span> spans) {
        int at = open + 1;
        while (at < close) {
            Token token = tokens.get(at);
            if (token.sym() == ExpressionSymbols.IDENTIFIER
                && !words.classNames().contains(token.text())) {
                // walk() never returns less than the index it was given, so this always advances.
                at = walk(tokens, at, owner, words, spans) + 1;
                continue;
            }
            at++;
        }
        return close;
    }

    /** The {@code )} matching the {@code (} at {@code open}, or -1 where the line has none yet. */
    private static int closeOf(List<Token> tokens, int open) {
        int depth = 0;
        for (int at = open; at < tokens.size(); at++) {
            String text = tokens.get(at).text();
            if ("(".equals(text))
                depth++;
            else if (")".equals(text) && --depth == 0)
                return at;
        }
        return -1;
    }

    /**
     * The class a statement's field names resolve against, or null when that cannot be told for sure.
     *
     * <p>Lexical, and deliberately timid. A statement with two {@code from}s has two scopes and this
     * says nothing; so does one with an alias after the class name, one that is not a {@code select},
     * and one whose {@code from} names something the model does not. Null is not a failure — it is the
     * old flat colouring, which is where this started.
     *
     * <p>Timid because of what the two mistakes cost. Saying nothing leaves a wrong field amber, which
     * is exactly what happens today. Naming the wrong root would draw correctly-written fields plain,
     * telling the operator the schema disagrees with them when it does not.
     *
     * <p>Comments are blanked first, so a {@code from} inside one is not a second scope, and the text
     * is lexed a line at a time because the lexer's columns restart at each one.
     */
    public static String rootClassOf(String statement, Vocabulary vocabulary) {
        if (statement == null || statement.isBlank())
            return null;
        Vocabulary words = vocabulary == null ? Vocabulary.EMPTY : vocabulary;
        if (words.schema() == null || words.classNames().isEmpty())
            return null;
        List<Token> tokens = new ArrayList<>();
        for (String line : DqlComments.blank(statement).split("\n", -1))
            tokens.addAll(lex(line));
        // A select and nothing else. An update or a delete names its table in lower case, which is not
        // a class name, and the colourer has never pretended otherwise.
        if (tokens.isEmpty() || !"select".equalsIgnoreCase(tokens.get(0).text()))
            return null;
        String root = null;
        for (int i = 0; i < tokens.size(); i++) {
            if (!"from".equalsIgnoreCase(tokens.get(i).text()))
                continue;
            if (root != null)
                return null;                        // a subquery or a join: two scopes, so say nothing
            Token name = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            if (name == null || !words.classNames().contains(name.text()))
                return null;
            Token after = i + 2 < tokens.size() ? tokens.get(i + 2) : null;
            if (after != null && (after.sym() == ExpressionSymbols.IDENTIFIER
                                  || "as".equalsIgnoreCase(after.text()) || ",".equals(after.text())))
                return null;                        // an alias, or a comma join: names this cannot follow
            root = name.text();
        }
        return root;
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
