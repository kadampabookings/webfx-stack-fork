package dev.webfx.stack.orm.dql.sqlcompiler;

import dev.webfx.stack.orm.dql.sqlcompiler.lci.mock.CompilerDomainModelReaderMock;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlCompiled;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.dbms.PostgresSyntax;
import dev.webfx.stack.orm.expression.parser.ExpressionParser;
import dev.webfx.stack.orm.expression.parser.lci.mock.ParserDomainModelReaderMock;
import dev.webfx.stack.orm.expression.terms.DqlStatement;
import dev.webfx.platform.console.spi.ConsoleProvider;
import dev.webfx.platform.service.SingleServiceProvider;

/**
 * That the chat read-scope conditions reach their rows without navigating.
 *
 * <p>{@link ClientReadScopeCheck} proves the mechanism in general; this one pins the four statement shapes
 * the chat feature actually sends, because they are the first rules written against a real schema and two of
 * them have nowhere local to stand.
 *
 * <h3>Why these rules are subqueries</h3>
 *
 * <p>Only {@code Conversation} carries the member: {@code viewer_person_id}, populated on every row. A chat
 * message does not — its own {@code person_id} is the message's AUTHOR, null on 37.6% of production rows
 * (every {@code system} message and most notes), so a rule testing it would blank every status event in every
 * thread for everybody. A reaction is a hop further still. The member is therefore one join away for
 * {@code ChatMessage} and two for {@code ChatMessageReaction} — and when these rules were written a scope
 * condition that navigated was refused by name in {@code SqlBuild.compileScopeCondition} (it no longer is:
 * see the last two checks).
 *
 * <p>The way out is the one the front-office ownership rule already uses: move the hop INSIDE a subquery, so
 * the scoped row contributes one local column and the subquery's table goes in its own {@code FROM} as
 * {@code tt1}, registering nothing on the outer build.
 *
 * <p><b>The last two checks are the reason to read this file.</b> They re-state the same rule as a dot path.
 * Until 2026-12-09 they required the compiler to REFUSE it, because a navigating condition on a joined entity
 * came out as an {@code ON} clause referencing an alias introduced by a later join. They now require the
 * exact SQL the compiler writes instead: the condition's joins in one parenthesised group with the scoped
 * table. The subquery rules above stay as they are; both forms are allowed.
 *
 * <h3>The alternative this made unnecessary</h3>
 *
 * <p>Before it was probed, the plan's fallback was to denormalise {@code viewer_person_id} and
 * {@code event_id} onto {@code chat_message} and {@code chat_message_reaction} — a migration, a trigger, a
 * backfill and two column classifications — on the assumption that a subquery might count as navigation. It
 * does not. The checks below are what withdrew that migration, which is why they are worth keeping even
 * though they duplicate the general form.
 *
 * <h3>Reading the SQL</h3>
 *
 * <p>The mock derives a foreign class by capitalising the field name, so {@code ChatMessageReaction.message}
 * resolves to a class called {@code Message} rather than {@code ChatMessage}. That is the mock's convention,
 * not the domain model's, and it is why the reaction rules below say {@code Message}. It cost a false
 * "refused" the first time these were run.
 *
 * @author Claude Code
 */
public class ChatReadScopeCheck {

    static int pass = 0, fail = 0;

    /** The member's own conversations, the hop moved inside a subquery so nothing navigates. */
    private static final String MEMBER_CONVERSATIONS =
        "(select id from Conversation where viewerPerson=CALLER_PERSON)";

    public static void main(String[] args) {
        // Without a silent provider, the parser's own logging throws a ServiceConfigurationError that masks
        // every real parse refusal — see ClientReadScopeCheck, which learned this first.
        SingleServiceProvider.registerServiceProvider(ConsoleProvider.class, new ConsoleProvider() {
            @Override public void error(String message, Throwable error) { }
        });

        // ── Conversation: the only root with a local answer ──────────────────────────────────────────────
        ClientReadScope.registerProvider((dc, token) ->
            "Conversation".equals(String.valueOf(dc))
                ? ExpressionParser.parseExpression("viewerPerson=CALLER_PERSON", dc, model())
                : null);

        // The back office reaches Conversation through a dot path on every inbox read, so this rule meets the
        // join injection point constantly. A local column test lands in the ON clause, parenthesised.
        check("Conversation reached by a join is scoped in its ON clause",
              "select id from ChatMessage m where conversation.event=$1",
              "select m.id, m.id from chat_message as m"
            + " join conversation j2 on j2.id=m.conversation_id and (j2.viewer_person_id=$2)"
            + " where j2.event_id=$1");

        // ── ChatMessage: one hop, so the rule is a subquery ──────────────────────────────────────────────
        ClientReadScope.registerProvider((dc, token) ->
            isChatMessage(dc)
                ? ExpressionParser.parseExpression("conversation in " + MEMBER_CONVERSATIONS, dc, model())
                : null);

        // The front-office thread read. The caller's own conversation=$1 survives: a scope condition is
        // AND-ed, so it can only narrow further — which is why this statement leaks nothing even when two
        // differently-scoped callers share one push subscription.
        // THE PARENTHESES AROUND THE CALLER'S OWN FILTER, in four expectations below: `where (<filter>)
        // and (<scope>)`. They arrived with the fix for the regrouping bypass (webfx-stack-fork 5ed7af34 on
        // staging, 7c6db818 on prod, 2026-11-29) — `and` binds tighter than `or`, so a caller writing
        // `where A or B` used to get `A or (B and scope)` and read the whole table through any scope.
        //
        // This file was NOT updated with that fix and had been failing ever since, unnoticed, because the
        // fix's own verification ran ClientReadScopeCheck and the modality-side ChatReadScopeCheck and not
        // this one. Four checks, red for the right reason, found 2026-11-29 while changing the rule below.
        // The expectations were updated by applying the fix's transformation — parenthesise the span
        // between `where` and the ` and (` at the same depth — not by pasting what the compiler now emits.
        check("ChatMessage at the select root keeps the caller's own filter",
              "select id, content from ChatMessage m where conversation=$1 and kind!=$2",
              "select m.id, m.id, m.content from chat_message as m"
            + " where (m.conversation_id=$1 and m.kind!=$2)"
            + " and (m.conversation_id in (select tt1.id from conversation as tt1 where tt1.viewer_person_id=$3))");

        // THE ONE THAT DECIDED IT: the scoped entity reached as a JOINED table, which is where
        // compileScopeCondition refused a navigating condition until 2026-12-09. The subquery arm compiled then
        // and still does.
        check("ChatMessage reached by a join takes its subquery rule into the ON clause",
              "select id from ChatMessageReaction r where message.conversation=$1",
              "select r.id, r.id from chat_message_reaction as r"
            + " join message j2 on j2.id=r.message_id"
            + " and (j2.conversation_id in (select tt1.id from conversation as tt1 where tt1.viewer_person_id=$2))"
            + " where j2.conversation_id=$1");

        // ── ChatMessageReaction: two hops, so two nested subqueries ──────────────────────────────────────
        ClientReadScope.registerProvider((dc, token) ->
            "ChatMessageReaction".equals(String.valueOf(dc))
                ? ExpressionParser.parseExpression(
                    "message in (select id from Message where conversation in " + MEMBER_CONVERSATIONS + ")",
                    dc, model())
                : null);

        // The reactions read lives in shared/ and is issued by BOTH apps with the same parameter, so it is
        // the statement most likely to have two scopes meet on it. Two levels deep is fine: scope-inside-
        // scope is off for the whole build tree, so neither level is scoped again by the entity it reads.
        check("ChatMessageReaction scopes two subqueries deep, contributing one local column",
              "select id, emoji from ChatMessageReaction r where message.conversation=$1",
              "select r.id, r.id, r.emoji from chat_message_reaction as r"
            + " join message j2 on j2.id=r.message_id where (j2.conversation_id=$1)"
            + " and (r.message_id in (select tt1.id from message as tt1"
            + " where tt1.conversation_id in (select ttt1.id from conversation as ttt1"
            + " where ttt1.viewer_person_id=$2)))");

        // ── The back-office arm: granted events, not the organisation ────────────────────────────────────
        // conversation.organization_id is NULL on every production row, so the boundary is the event — and
        // event.organization would be a PATH, which is the refusal below.
        ClientReadScope.registerProvider((dc, token) ->
            isChatMessage(dc)
                ? ExpressionParser.parseExpression(
                    "conversation in (select id from Conversation where event in CALLER_GRANTED_EVENTS)",
                    dc, model())
                : null);

        check("the back-office arm binds granted events as an array, not an in-list",
              "select id from ChatMessage m where conversation=$1",
              "select m.id, m.id from chat_message as m where (m.conversation_id=$1)"
            + " and (m.conversation_id in (select tt1.id from conversation as tt1 where tt1.event_id=any($2)))");

        // ── THE BACK-OFFICE ARM, which has TWO arms and is the one that will actually run ───────────────
        // A grant row names an event, an event type, or neither, and an organisation-wide one never widens
        // into granted events — 33 of 43 staging grant rows are organisation-wide and 18 of 25 back-office
        // users hold no event grant at all. So `event in CALLER_GRANTED_EVENTS` alone binds an empty array
        // for most operators and the support inbox returns nothing. The second arm reaches the organisation
        // through a SUBQUERY, because event.organization is a path and a path is refused at both points.
        //
        // BOTH ARMS IN ONE SUBQUERY, since 2026-11-29, and the move is visible in the sql below: the
        // disjunction is now INSIDE the event subquery rather than on the scoped table. Same rows — event_id
        // is a foreign key to event.id — but a top-level `or` on conversation/document defeats their
        // event_id index and makes the scope cost a full scan. Measured on staging: Document 343 ms -> 1 ms,
        // Person 3,357 ms -> 304 ms. What the expectations pin here is that the shape reaching Postgres is
        // `col in (select …)`, which it can plan as a semi-join, and not `col=any(…) or col in (select …)`,
        // which it cannot.
        //
        // The parentheses the injection adds stay load-bearing and are pinned in ClientReadScopeCheck
        // instead, where they belong: they protect the CALLER's filter, which is the side an attacker
        // writes, and they must hold whatever shape this rule takes.
        ClientReadScope.registerProvider((dc, token) ->
            "Conversation".equals(String.valueOf(dc))
                ? ExpressionParser.parseExpression(
                    "event in (select id from Event where id in CALLER_GRANTED_EVENTS"
                  + " or organization in CALLER_GRANTED_ORGANIZATIONS)",
                    dc, model())
                : null);

        check("the back-office arm at the root leaves the caller's own filter outside it",
              "select id, status from Conversation c where type=$1",
              "select c.id, c.id, c.status from conversation as c where (c.type=$1)"
            + " and (c.event_id in (select tt1.id from event as tt1"
            + " where tt1.id=any($2) or tt1.organization_id=any($3)))");

        check("and survives the join the back-office inbox makes on every read",
              "select id from ChatMessage m where conversation.event=$1",
              "select m.id, m.id from chat_message as m"
            + " join conversation j2 on j2.id=m.conversation_id"
            + " and (j2.event_id in (select tt1.id from event as tt1"
            + " where tt1.id=any($2) or tt1.organization_id=any($3)))"
            + " where j2.event_id=$1");

        // ── THE BOUNDARY, MOVED (2026-12-09). Until then a rule that navigated was REFUSED, at both points.
        //
        // History. compileScopeCondition first tested a re-entrancy flag that could not fire, and what came
        // out was an ON clause referencing an alias introduced by a LATER join:
        //
        //   join message j2 on j2.id=r.message_id and (j3.viewer_person_id=$2)
        //   join conversation j3 on j3.id=j2.conversation_id
        //
        // which Postgres rejects with `missing FROM-clause entry for table "j3"` (H-07). The fix then was to
        // refuse navigation by name, and at the root too, so that a rule could not pass every test rooted at
        // its entity and throw the first time another statement joined it.
        //
        // Why it is allowed now: a hop written as a subquery makes Postgres build the caller's whole granted
        // set before joining - a back office's whole-event attendance read measured 3-10 s against 0.13-0.8 s
        // unscoped, the path form 0.18 s. So the joins a condition registers on a JOINED table are written
        // inside one parenthesised group with it, inner-joined, and the ON reads only what the group holds.
        // At the root they are ordinary joins before the WHERE that reads them, as they always compiled.
        // These two cases pin both shapes exactly; the old refusal case is the second one.
        ClientReadScope.registerProvider((dc, token) ->
            isChatMessage(dc)
                ? ExpressionParser.parseExpression("conversation.viewerPerson=CALLER_PERSON", dc, model())
                : null);

        check("a dot-path rule at the select root joins before the WHERE that reads it",
              "select id, content from ChatMessage m where conversation=$1",
              "select m.id, m.id, m.content from chat_message as m join conversation j2 on j2.id=m.conversation_id"
              + " where (m.conversation_id=$1) and (j2.viewer_person_id=$2)");

        check("a dot-path rule on a joined entity is written as one group, its ON reading only the group",
              "select id from ChatMessageReaction r where message.conversation=$1",
              "select r.id, r.id from chat_message_reaction as r"
              + " join (message j2 join conversation j3 on j3.id=j2.conversation_id)"
              + " on j2.id=r.message_id and (j3.viewer_person_id=$2) where j2.conversation_id=$1");

        // Under a LEFT join the group is left-joined as a whole: an unreadable message nulls its columns and
        // keeps the reaction row, as the ON clause has always done for a scoped join.
        check("a navigating rule under a left join keeps the outer row, the whole group left-joined",
              "select message.content from ChatMessageReaction r",
              "select r.id, j2.content from chat_message_reaction as r"
              + " left join (message j2 join conversation j3 on j3.id=j2.conversation_id)"
              + " on j2.id=r.message_id and (j3.viewer_person_id=$1)");

        // The statement's own path through a hop the rule made reuses it (Join.equals), and continues AFTER
        // the group: the group's aliases are visible to every join written after it.
        check("a statement's path through the rule's hop reuses it and continues after the group",
              "select id, message.conversation.event.name from ChatMessageReaction r",
              "select r.id, r.id, j4.name from chat_message_reaction as r"
              + " left join (message j2 join conversation j3 on j3.id=j2.conversation_id)"
              + " on j2.id=r.message_id and (j3.viewer_person_id=$1) left join event j4 on j4.id=j3.event_id");

        // A join a RULE made carries no scope of its own (nothing is asked inside a condition). When the
        // STATEMENT then reads columns through it, it must get its table's own rule: Conversation is given
        // one here, and every shape below has to carry it wherever the statement reads conversation columns.
        ClientReadScope.registerProvider((dc, token) ->
            isChatMessage(dc)
                ? ExpressionParser.parseExpression("conversation.viewerPerson=CALLER_PERSON", dc, model())
                : "Conversation".equals(String.valueOf(dc))
                ? ExpressionParser.parseExpression("status='open'", dc, model())
                : null);
        //
        // The trade, stated: a rule's join is INNER, so where the joined table's own rule refuses the row the
        // scoped row goes too, rather than surviving with null columns as a statement's left join would let
        // it. Stricter, never wider - and for a rule that already requires what the joined table's rule does
        // (the back office's DocumentLine and Attendance rules require the booking's event to be granted,
        // which is Document's rule) it changes nothing.
        // Where that rule is WRITTEN matters as much: not in the reused join's own ON, which may only read what
        // precedes it, but in the group's ON (inside a group) or the WHERE (joined by a root's rule).
        check("a statement reading through a join a rule made inside a group gets that table's own rule, in the group's ON",
              "select id, message.conversation.type from ChatMessageReaction r",
              "select r.id, r.id, j3.type from chat_message_reaction as r"
              + " left join (message j2 join conversation j3 on j3.id=j2.conversation_id)"
              + " on j2.id=r.message_id and (j3.viewer_person_id=$1) and (j3.status='open')");
        check("a statement reaching the root rule's join AFTER the rule gets that table's own rule, in the WHERE",
              "select id from ChatMessage m order by conversation.type",
              "select m.id, m.id from chat_message as m join conversation j2 on j2.id=m.conversation_id"
              + " where (j2.viewer_person_id=$1) and (j2.status='open') order by j2.type");
        check("and BEFORE the rule, the rule reusing the statement's join keeps it",
              "select id, conversation.type from ChatMessage m",
              "select m.id, m.id, j2.type from chat_message as m join conversation j2 on j2.id=m.conversation_id and (j2.status='open')"
              + " where (j2.viewer_person_id=$1)");

        // THE SHAPE POSTGRES CAUGHT (dql-sql-corpus, prepared on staging, 2026-12-09): a rule that joins two hops
        // (attendance's documentLine.document), then the statement reusing the FIRST hop, whose own rule reads the
        // SECOND (DocumentLine's document.event). In the first hop's ON it read a table joined after it:
        //   join message j2 on j2.id=r.message_id and (j3.viewer_person_id=$1) join conversation j3 on ...
        // `missing FROM-clause entry for table "j3"`. In the WHERE, every hop is visible. The two rules come to the
        // same condition on the same row here, so it is written once (SqlBuild.isRequiredByWhere).
        ClientReadScope.registerProvider((dc, token) ->
            "ChatMessageReaction".equals(String.valueOf(dc))
                ? ExpressionParser.parseExpression("message.conversation.viewerPerson=CALLER_PERSON", dc, model())
                : isChatMessage(dc)
                ? ExpressionParser.parseExpression("conversation.viewerPerson=CALLER_PERSON", dc, model())
                : null);
        check("a reused first hop whose own rule reads the second hop is ruled in the WHERE, never in its own ON",
              "select id from ChatMessageReaction r order by message.content",
              "select r.id, r.id from chat_message_reaction as r join message j2 on j2.id=r.message_id"
              + " join conversation j3 on j3.id=j2.conversation_id where (j3.viewer_person_id=$1)"
              + " order by j2.content");
        check("(the statement reaching the first hop BEFORE the rule: a group, the rule reusing it)",
              "select id, message.content from ChatMessageReaction r",
              "select r.id, r.id, j2.content from chat_message_reaction as r"
              + " join (message j2 join conversation j3 on j3.id=j2.conversation_id) on j2.id=r.message_id"
              + " where (j3.viewer_person_id=$1)");

        System.out.println(fail == 0 ? "\nALL " + pass + " PASS" : "\n" + fail + " FAILED");
        if (fail > 0)
            throw new AssertionError(fail + " chat scope checks failed");
    }

    /** The mock calls it Message when it is reached through {@code ChatMessageReaction.message}; see javadoc. */
    private static boolean isChatMessage(Object domainClass) {
        String name = String.valueOf(domainClass);
        return "ChatMessage".equals(name) || "Message".equals(name);
    }

    private static void check(String what, String dql, String expectedSql) {
        try {
            SqlCompiled compiled = compile(dql);
            if (expectedSql.equals(compiled.getSql())) {
                pass++;
                System.out.println("  ok   " + what);
            } else {
                fail++;
                System.out.println("  FAIL " + what);
                System.out.println("         got      " + compiled.getSql());
                System.out.println("         expected " + expectedSql);
            }
        } catch (Throwable t) {
            fail++;
            System.out.println("  FAIL " + what + " — threw " + t);
        }
    }

    private static SqlCompiled compile(String dql) {
        DqlStatement<?> statement = ExpressionParser.parseStatement(dql, model());
        return ExpressionSqlCompiler.compileRead(
                statement, 5, ReadMode.SQL_ONLY, PostgresSyntax.get(), compilerModel());
    }

    /**
     * FKs declared up front: the mock otherwise learns FK-ness lazily on the first dot navigation, so the
     * same field compiles to "conversation" in one check and "conversation_id" in another depending on
     * which ran first — the trap ClientReadScopeCheck records for Document.person.
     */
    private static CompilerDomainModelReaderMock compilerModel() {
        return new CompilerDomainModelReaderMock()
                .declareAsForeignField("ChatMessage", "conversation")
                .declareAsForeignField("Message", "conversation")
                .declareAsForeignField("ChatMessageReaction", "message")
                .declareAsForeignField("Conversation", "viewerPerson")
                .declareAsForeignField("Conversation", "event")
                .declareAsForeignField("Event", "organization");
    }

    private static ParserDomainModelReaderMock model() {
        return new ParserDomainModelReaderMock()
                .declareFields("Conversation", "id,viewerPerson,event,type,status")
                .declareFields("ChatMessage", "id,conversation,person,kind,content")
                .declareFields("Message", "id,conversation,person,kind,content")
                .declareFields("ChatMessageReaction", "id,message,person,emoji")
                .declareFields("Event", "id,organization,name");
    }
}
