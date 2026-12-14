package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.db.query.cli.DqlColouring.Span;
import dev.webfx.stack.db.query.cli.DqlColouring.Vocabulary;

import java.util.Map;
import java.util.Set;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * That a field name is coloured as a field of THIS statement's class, not of any class at all.
 *
 * <h3>What was wrong</h3>
 *
 * <p>The colourer held one flat set of every field name in the model, so {@code name} was amber in
 * {@code select name from AllocationRule} — a class with no such field. Wrong, and invisible to anyone
 * who did not already know the model, which is everyone the tool is for.
 *
 * <h3>The direction of the fix, which is the thing to keep</h3>
 *
 * <p>It only ever DEMOTES, and only from a root it is sure of. The two mistakes do not cost the same:
 * leaving a wrong field amber is what happens today, while drawing a correctly-written field plain
 * tells the operator the schema disagrees with them when it does not — the window lying about the
 * model it exists to describe. So every uncertainty resolves to the old behaviour, and the second half
 * of this check is a list of the uncertainties, each asserted to give up rather than guess.
 *
 * <p>The schema here is written out by hand rather than loaded, so the cases say what they mean and a
 * model change cannot quietly turn one into a different case. That the real model answers the same way
 * is a separate check, next to the real model.
 *
 * @author Claude Code
 */
public final class DqlFieldScopeCheck {

    // AllocationRule deliberately has no `name` -- the statement that started this.
    private static final Map<String, Set<String>> FIELDS = Map.of(
        "AllocationRule", Set.of("active", "organization"),
        "Book", Set.of("name", "code"),
        // DELIBERATELY WITHOUT `name`. The group bug hid behind a coincidence in the real model --
        // Organization has a `name` of its own, so `country.(name, …)` resolved against the root and
        // came out amber anyway. Here the root has no twin, so a group resolved against the wrong
        // owner has nowhere to hide.
        "DocumentLine", Set.of("site", "siteOrd"),
        "Site", Set.of("name", "id", "area"),
        "Area", Set.of("name"));

    private static final Map<String, String> FOREIGN =
        Map.of("DocumentLine.site", "Site", "Site.area", "Area");

    private static final Vocabulary WORDS = new Vocabulary(FIELDS.keySet(),
        Set.of("name", "code", "active", "organization", "site", "siteOrd", "id"),
        new DqlColouring.Schema() {
            @Override
            public boolean hasField(String className, String fieldName) {
                return FIELDS.getOrDefault(className, Set.of()).contains(fieldName);
            }

            @Override
            public String targetOf(String className, String fieldName) {
                return FOREIGN.get(className + "." + fieldName);
            }
        });

    /** The same vocabulary with no schema: what the colourer did before, kept to compare against. */
    private static final Vocabulary FLAT = new Vocabulary(WORDS.classNames(), WORDS.fieldNames());

    public static void main(String[] args) {

        section("a field is a field of ITS class:");
        colours("the statement that started this: AllocationRule has no `name`",
                "select name from AllocationRule where active",
                "KKKKKK .... KKKK CCCCCCCCCCCCCC KKKKK FFFFFF");
        colours("and Book, which has one, still draws it as a field",
                "select name from Book",
                "KKKKKK FFFF KKKK CCCC");
        colours("a dotted path is followed hop by hop",
                "select site.name from DocumentLine",
                "KKKKKK FFFF.FFFF KKKK CCCCCCCCCCCC");
        colours("a hop that is not a field of the class it hangs off is plain",
                "select site.nope from DocumentLine",
                "KKKKKK FFFF..... KKKK CCCCCCCCCCCC");
        colours("and so is everything after a step that is not a foreign key at all",
                "select siteOrd.name from DocumentLine",
                "KKKKKK FFFFFFF..... KKKK CCCCCCCCCCCC");

        section("the same statements, with no schema, colour as they always did:");
        check("`name` on AllocationRule was amber before this check existed",
              mask("select name from AllocationRule", FLAT, null)
                  .equals("KKKKKK FFFF KKKK CCCCCCCCCCCCCC"));

        section("a root is read from the statement, not from the line:");
        check("`from` below the field it explains still scopes it",
              "AllocationRule".equals(DqlColouring.rootClassOf("select name\nfrom AllocationRule", WORDS)));
        check("and a comment holding a `from` is not a second scope",
              "Book".equals(DqlColouring.rootClassOf("select name /* from Site */ from Book", WORDS)));

        section("every uncertainty gives up, and gives up to the OLD behaviour:");
        gives_up("a subquery has a scope of its own", "select (select name from Site) from Book");
        gives_up("so does a comma join", "select name from Book, Site");
        gives_up("an alias is a name this cannot follow", "select b.name from Book b");
        gives_up("spelt with `as`, equally", "select b.name from Book as b");
        gives_up("an update names its table in lower case, not as a class", "update book set name='x'");
        gives_up("a `from` naming something the model does not have", "select name from Wibble");
        gives_up("a statement with no `from` yet, which is most of them while typing", "select na");
        check("and with no schema there is no root to find, whatever the statement says",
              DqlColouring.rootClassOf("select name from Book", FLAT) == null);

        section("a resolved field carries the class it resolved against:");
        check("`site` on DocumentLine knows it is DocumentLine's",
              "DocumentLine".equals(ownerOf("select site.name from DocumentLine", 7)));
        check("and `name` after the hop knows it is Site's, which is the point of carrying it",
              "Site".equals(ownerOf("select site.name from DocumentLine", 12)));
        check("a field nobody could resolve carries nothing",
              ownerOf("select b.name from Book b", 9) == null);
        check("and neither does a class name",
              ownerOf("select name from Book", 17) == null);

        section("a `.( … )` group is scoped by the field it hangs off:");
        // THE WHOLE POINT, in one line. Neither name is a field of DocumentLine; both are reached
        // through `site`, and before this they were both drawn plain for being asked of the root.
        colours("both items of a group resolve from the field, not from the root",
                "select site.(name, id) from DocumentLine",
                "KKKKKK FFFF..FFFF. FF. KKKK CCCCCCCCCCCC");
        colours("and an item may hop on from there",
                "select site.(name, area.name) from DocumentLine",
                "KKKKKK FFFF..FFFF. FFFF.FFFF. KKKK CCCCCCCCCCCC");
        // Swapping them is how the cause was pinned down: if the comma were breaking it, the plain
        // one would stay on the right. It moved, so it was the parenthesis.
        colours("in either order, which is what says the comma was never the problem",
                "select site.(area.name, name) from DocumentLine",
                "KKKKKK FFFF..FFFF.FFFF. FFFF. KKKK CCCCCCCCCCCC");
        colours("a group of a group is still just paths from an owner",
                "select site.(name, area.(name)) from DocumentLine",
                "KKKKKK FFFF..FFFF. FFFF..FFFF.. KKKK CCCCCCCCCCCC");
        // A field the owner has not got is plain INSIDE a group exactly as it is outside one.
        colours("and a name the field's class has not got is still plain",
                "select site.(name, code) from DocumentLine",
                "KKKKKK FFFF..FFFF. ..... KKKK CCCCCCCCCCCC");
        colours("a group hanging off a field that did not resolve resolves nothing",
                "select wibble.(name, id) from DocumentLine",
                "KKKKKK ............. ... KKKK CCCCCCCCCCCC");
        // Somebody is halfway through typing one of these most of the time it is looked at.
        // Not scoped, and that is the point: a half-typed group is coloured by the flat rules it
        // always was, and `from` and the class after it keep theirs.
        colours("an unclosed group is not yet a group, and leaves the line alone",
                "select site.(name, id from DocumentLine",
                "KKKKKK FFFF....... .. KKKK CCCCCCCCCCCC");
        check("an item carries the class it resolved against, not the root",
              "Site".equals(ownerOf("select site.(name, id) from DocumentLine", 13)));
        check("and one a hop further carries the class IT landed on",
              "Area".equals(ownerOf("select site.(name, area.name) from DocumentLine", 24)));

        section("giving up means the old colours, not none:");
        check("the alias statement still colours its class and keywords",
              mask("select b.name from Book b", WORDS, DqlColouring.rootClassOf("select b.name from Book b", WORDS))
                  .equals("KKKKKK ..FFFF KKKK CCCC ."));

        System.exit(report("DqlFieldScopeCheck"));
    }

    /** Asserts the mask a line draws when scoped by the root its own statement names. */
    private static void colours(String what, String line, String expected) {
        String root = DqlColouring.rootClassOf(line, WORDS);
        String actual = mask(line, WORDS, root);
        check(what + "\n     " + line + "\n     " + actual
              + (actual.equals(expected) ? "" : "\n     " + expected + "  ← expected"),
              actual.equals(expected));
    }

    private static void gives_up(String what, String statement) {
        String root = DqlColouring.rootClassOf(statement, WORDS);
        check(what + " → " + (root == null ? "no root" : "root " + root), root == null);
    }

    /** The class the span covering that column resolved against, or null if it has none. */
    private static String ownerOf(String statement, int column) {
        for (Span span : DqlColouring.spans(statement, WORDS, false,
                                            DqlColouring.rootClassOf(statement, WORDS)))
            if (span.start() <= column && column < span.end())
                return span.owner();
        return null;
    }

    private static String mask(String line, Vocabulary vocabulary, String rootClass) {
        char[] out = new char[line.length()];
        for (int i = 0; i < out.length; i++)
            out[i] = line.charAt(i) == ' ' ? ' ' : '.';
        for (Span span : DqlColouring.spans(line, vocabulary, false, rootClass)) {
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
}
