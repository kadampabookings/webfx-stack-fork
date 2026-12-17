package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.db.query.cli.StatementShape.Shape;
import dev.webfx.stack.db.query.cli.StatementShape.Verb;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * That a write is never mistaken for a read, and that a bounded rewrite says what it is bound to.
 *
 * <h3>What this check can reach, and what it cannot</h3>
 *
 * <p>No domain model loads in this process — the snapshot is decoded through codecs that register at boot
 * level 2 — so {@link StatementShape#of} here is always the FALLBACK path, which is exactly the path worth
 * checking offline: it is the one that runs while a statement is being typed, and the one that has to fail
 * in the safe direction. The parsed path, with a real model and real entities, is
 * {@code WriteShapeCheck} in {@code kbs-cli-application}, where the model does load.
 *
 * <p>The shapes built by hand below carry a null where TREE beside their where text. That is not a
 * pretence: a where holding no {@code $n} collects no parameter references, so null and a parsed literal
 * where answer identically to everything asked here. Every case that needs a real tree — which is every
 * case about positional parameters — is in the other check, against a parsed statement.
 *
 * @author Claude Code
 */
public final class StatementShapeCheck {

    private static Shape update(String entity, String alias, String set, String where) {
        return new Shape(Verb.UPDATE, entity, alias, set, where, null, true);
    }

    public static void main(String[] args) {
        section("The first word, which is all there is before a statement parses");
        check("insert", StatementShape.firstWordVerb("insert Document set x=1") == Verb.INSERT);
        check("update", StatementShape.firstWordVerb("update Document set x=1") == Verb.UPDATE);
        check("delete", StatementShape.firstWordVerb("delete Document where id=1") == Verb.DELETE);
        check("select", StatementShape.firstWordVerb("select id from Document") == Verb.SELECT);
        check("a CTE is a read, because the grammar allows 'with' only in front of a select",
              StatementShape.firstWordVerb("with d as (select id from Document) select * from d")
              == Verb.SELECT);
        check("case does not matter", StatementShape.firstWordVerb("UPDATE Document") == Verb.UPDATE);
        check("leading space does not matter",
              StatementShape.firstWordVerb("\n   delete Document") == Verb.DELETE);
        check("a parenthesised select is still a select",
              StatementShape.firstWordVerb("(select id from Document)") == Verb.SELECT);
        check("a tab after the verb ends it",
              StatementShape.firstWordVerb("update\tDocument set x=1") == Verb.UPDATE);
        check("nothing is unrecognised", StatementShape.firstWordVerb("") == Verb.UNRECOGNISED);
        check("null is unrecognised", StatementShape.firstWordVerb(null) == Verb.UNRECOGNISED);
        check("a word nobody's grammar has is unrecognised",
              StatementShape.firstWordVerb("truncate Document") == Verb.UNRECOGNISED);
        // The asymmetry the fallback exists for: a half-typed write must not read as a read.
        check("a write half-typed is still a write",
              StatementShape.firstWordVerb("update Doc") == Verb.UPDATE);

        section("A statement NO model can parse still answers with its verb, and says it was not parsed");
        // Deliberately a class nothing declares, rather than a valid statement with no model loaded. The
        // second would assert the same things today and stop asserting them the day this check's
        // classpath gains a model — which is exactly what the suite's classpath has, and it is why the
        // noise below appears there: asking for a data source model boots a load that fails loudly on a
        // classpath whose codecs are not registered. The verdicts here do not depend on it either way.
        Shape fallback = StatementShape.of(null, "update NoSuchClassAnywhere set verified=true");
        check("the verb still comes out", fallback.verb() == Verb.UPDATE);
        check("and it is marked as not parsed, so nothing downstream trusts the rest",
              !fallback.fromParser());
        check("so the entity is not guessed at", fallback.entity() == null);
        check("nor the where", fallback.where() == null);
        // DQL's comments are Java's, not SQL's: '//' and '/* */'. '--' lexes as two minus signs and the
        // parser refuses the line, which is why it is not written here — see DqlComments.
        check("a comment ahead of the verb does not hide it",
              StatementShape.of(null, "// careful\ndelete NoSuchClassAnywhere where id=1").verb()
              == Verb.DELETE);
        // The one that would be worst: a comment mentioning a verb must not become the verb.
        check("and a verb inside a comment is not the statement's verb",
              StatementShape.of(null, "/* update everything */ select id from NoSuchClassAnywhere")
                  .verb() == Verb.SELECT);

        section("Which verbs write");
        check("insert writes", Verb.INSERT.writes());
        check("update writes", Verb.UPDATE.writes());
        check("delete writes", Verb.DELETE.writes());
        check("select does not", !Verb.SELECT.writes());
        check("and neither does a statement nobody could read",
              !Verb.UNRECOGNISED.writes());

        section("The probe: the read that lists the rows a write would change");
        WritePreview.Probe probe = WritePreview.probeFor(
            update("Document", null, "verified=true", "event=2044"), new Object[0], null);
        check("it is runnable", probe.isRunnable());
        check("it asks for the ids of the rows the where matches",
              "select id from Document where event=2044".equals(probe.statement()));
        WritePreview.Probe aliased = WritePreview.probeFor(
            update("Document", "d", "verified=true", "d.event=2044"), new Object[0], null);
        check("the alias is carried over, since the where may use it",
              "select id from Document d where d.event=2044".equals(aliased.statement()));

        section("What has no rows to list, and says which");
        check("a read has none to change",
              !WritePreview.probeFor(new Shape(Verb.SELECT, null, null, null, null, null, true),
                                     new Object[0], null).isRunnable());
        WritePreview.Probe inserting = WritePreview.probeFor(
            new Shape(Verb.INSERT, "Document", null, "event=2044", null, null, true), new Object[0], null);
        check("an insert has none either", !inserting.isRunnable());
        check("and it says why rather than only that it cannot",
              inserting.refusal().contains("creates rows"));
        WritePreview.Probe unparsed = WritePreview.probeFor(
            new Shape(Verb.UPDATE, null, null, null, null, null, false), new Object[0], null);
        check("an unparsed statement cannot be taken apart", !unparsed.isRunnable());
        check("and the refusal does not claim the statement is invalid — that is the server's to say",
              unparsed.refusal().contains("server is still the judge"));
        WritePreview.Probe everything = WritePreview.probeFor(
            new Shape(Verb.UPDATE, "Document", null, "verified=true", null, null, true),
            new Object[0], null);
        check("an update with no where names no rows to list", !everything.isRunnable());
        check("and the refusal says it is the whole table",
              everything.refusal().contains("every row in Document"));
        check("nothing at all is refused rather than thrown",
              !WritePreview.probeFor(null, new Object[0], null).isRunnable());

        section("The bounded rewrite: what was approved is what runs");
        check("an update is rebuilt with its set clause and the ids",
              "update Document set verified=true where id in (11, 12)".equals(
                  WritePreview.boundTo(update("Document", null, "verified=true", "event=2044"),
                                       java.util.List.of("11", "12"))));
        check("a delete keeps no set clause",
              "delete Document where id in (7)".equals(
                  WritePreview.boundTo(new Shape(Verb.DELETE, "Document", null, null, "event=2044",
                                                 null, true), java.util.List.of("7"))));
        check("the alias is kept, because the set clause may use it",
              "update Document d set d.verified=true where id in (3)".equals(
                  WritePreview.boundTo(update("Document", "d", "d.verified=true", "d.event=2044"),
                                       java.util.List.of("3"))));
        check("no rows means there is nothing to bind to",
              WritePreview.boundTo(update("Document", null, "verified=true", "event=2044"),
                                   java.util.List.of()) == null);
        check("and so does a null list",
              WritePreview.boundTo(update("Document", null, "verified=true", "event=2044"), null) == null);
        // Not a safety limit and the message says so: the write may still be sent as written. What is
        // refused is writing a thousand-and-one ids into one statement nobody can read.
        java.util.List<String> tooMany = new java.util.ArrayList<>();
        for (int i = 0; i < WritePreview.MOST_IDS_WORTH_LISTING + 1; i++)
            tooMany.add(String.valueOf(i + 1));
        check("more ids than are worth listing is not rewritten",
              WritePreview.boundTo(update("Document", null, "verified=true", "event=2044"), tooMany)
              == null);
        check("and exactly the cap still is",
              WritePreview.boundTo(update("Document", null, "verified=true", "event=2044"),
                                   tooMany.subList(0, WritePreview.MOST_IDS_WORTH_LISTING)) != null);
        check("an insert is never rewritten this way",
              WritePreview.boundTo(new Shape(Verb.INSERT, "Document", null, "event=2044", null, null,
                                             true), java.util.List.of("1")) == null);

        section("Nothing but a number is written into that statement");
        // This is the one place in the tool that builds a statement by concatenation. The ids come back
        // from the server as values this tool read itself, not as anything typed — and the rule of such a
        // place is that it proves that again rather than assuming it.
        check("a non-number is refused rather than written in", refusesId("1); delete Document --"));
        check("an empty id is refused", refusesId(""));
        check("a null id is refused", refusesId(null));
        check("a negative number is refused, since an id is not one", refusesId("-1"));
        check("a number with a space is refused", refusesId("1 "));
        check("and a plain number is not refused",
              WritePreview.boundTo(update("Document", null, "verified=true", "event=2044"),
                                   java.util.List.of("1963")) != null);

        section("What a parser that never looked is allowed to say about a statement: nothing");
        // THE ONE THING THIS PROCESS CAN CHECK THAT THE WINDOW'S CHECKS CANNOT. parseRefusal exists so a
        // window can warn an operator before sending a statement the server will refuse and log - but no
        // domain model loads here (see the class javadoc), and a warning raised on the strength of not
        // having looked would be the worst kind: right about nothing, wrong at random, and ignored by the
        // second day. Null for everything is the correct answer when there is nothing to judge with.
        check("with no model, a statement nobody could parse still draws no complaint",
              StatementShape.parseRefusal("no-such-data-source", "select nonsense from Nowhere") == null);
        check("nor does a perfectly good one",
              StatementShape.parseRefusal("no-such-data-source", "select id from Document") == null);
        check("nor does an empty statement, a null one, or a comment",
              StatementShape.parseRefusal("no-such-data-source", "") == null
              && StatementShape.parseRefusal("no-such-data-source", null) == null
              && StatementShape.parseRefusal("no-such-data-source", "-- a note") == null);
        // Asking is not supposed to be able to break the caller either: the window asks on the way to
        // sending, and an exception here would stop a statement that the server might well have run.
        check("and asking costs no exception, whatever the data source is called",
              StatementShape.parseRefusal(null, "select id from Document") == null);

        System.exit(report("StatementShapeCheck"));
    }

    private static boolean refusesId(String id) {
        java.util.List<String> ids = new java.util.ArrayList<>();
        ids.add(id);
        try {
            WritePreview.boundTo(update("Document", null, "verified=true", "event=2044"), ids);
            return false;
        } catch (IllegalArgumentException refused) {
            return true;
        }
    }
}
