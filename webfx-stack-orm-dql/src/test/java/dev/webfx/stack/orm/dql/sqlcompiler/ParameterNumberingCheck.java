package dev.webfx.stack.orm.dql.sqlcompiler;

import dev.webfx.stack.orm.dql.sqlcompiler.lci.mock.CompilerDomainModelReaderMock;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlCompiled;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.dbms.PostgresSyntax;
import dev.webfx.stack.orm.expression.parser.ExpressionParser;
import dev.webfx.stack.orm.expression.parser.lci.mock.ParserDomainModelReaderMock;
import dev.webfx.stack.orm.expression.terms.DqlStatement;
import dev.webfx.stack.orm.expression.terms.Select;

/**
 * That a statement's parameters land in one numbering rather than two overlapping ones.
 *
 * <p>Named parameters used to be numbered in a counter of their own starting at 1, so {@code ?caller}
 * beside {@code event=$1} compiled to {@code $1} as well and the two shared a placeholder. No client can
 * send both — a QueryArgument names all of its values or none — so the collision was unreachable until the
 * SERVER began adding terms to a client's statement, which is what read-authorization scope injection does.
 *
 * <p>The two cases worth keeping an eye on are the ones asserting NO change: pure positional and pure named
 * are what every statement in the system is today, and this exists as much to hold them still as to fix the
 * mixed case.
 *
 * <p>The subquery case is the one that would break first under a cheaper implementation. A maximum computed
 * by walking the outer clauses would miss a {@code $n} that only a subquery mentions, and would then hand a
 * named parameter a slot already in use. It is here because it is the case a rewrite would get wrong.
 */
public class ParameterNumberingCheck {

    static int pass = 0, fail = 0;

    public static void main(String[] args) {
        // Unchanged: every statement the system sends today is one of these two.
        check("pure positional", "select id from Document d where event=$1 and ref=$2",
                "d.event=$1 and d.\"ref\"=$2", "[]", 2);
        check("pure named still starts at 1", "select id from Document d where event=?event and ref=?ref",
                "d.event=$1 and d.\"ref\"=$2", "[event, ref]", 0);

        // Fixed: a name now lands past the caller's own block instead of on top of it.
        check("mixed, one positional", "select id from Document d where event=$1 and ref=?ref",
                "d.event=$1 and d.\"ref\"=$2", "[ref]", 1);
        check("mixed, two positional", "select id from Document d where event=$1 and ref=$2 and cart=?caller",
                "d.event=$1 and d.\"ref\"=$2 and d.cart=$3", "[caller]", 2);
        check("positional only inside a subquery",
                "select id from Document d where cart=?caller and id in (select document from DocumentLine where item=$1 and id=$2)",
                "d.cart=$3 and d.id in (select tt1.document from document_line as tt1 where tt1.item=$1 and tt1.id=$2)",
                "[caller]", 2);

        // The maximum is the highest index, not the count, and not the order they appear in.
        check("out of order", "select id from Document d where event=$2 and ref=$1 and cart=?caller",
                "d.event=$2 and d.\"ref\"=$1 and d.cart=$3", "[caller]", 2);

        // Every clause that can hold an expression has to be counted. offset was missed on the first
        // attempt, and a missed clause is a maximum too low, which is a silent collision.
        check("offset counts toward the maximum",
                "select id from Document d where person=CALLER_PERSON order by ref limit $1 offset $2",
                "order by d.\"ref\" limit $1 offset $2", "[caller.person]", 2);

        // CALLER_PERSON is a term, not a parameter — the client cannot supply a value for it — and it
        // compiles to a bound slot above the caller's own $n. A literal here would be cached with the
        // statement text and served to the next caller, which is the whole reason it is a parameter.
        check("caller term takes a slot above the positional block",
                "select id from Document d where person=CALLER_PERSON and event=$1",
                "d.person=$2 and d.event=$1", "[caller.person]", 1);
        check("caller term with no positional parameters",
                "select id from Document d where person=CALLER_PERSON",
                "d.person=$1", "[caller.person]", 0);
        check("the same caller term twice reuses its slot",
                "select id from Document d where person=CALLER_PERSON and event=$1 and cart=CALLER_PERSON",
                "d.person=$2 and d.event=$1 and d.cart=$2", "[caller.person]", 1);
        check("two different caller terms take two slots",
                "select id from Document d where person=CALLER_PERSON and event=$1 and cart=CALLER_ACCOUNT",
                "d.person=$2 and d.event=$1 and d.cart=$3", "[caller.person, caller.account]", 1);
        check("caller term inside a subquery shares the statement's numbering",
                "select id from Document d where event=$1 and id in (select document from DocumentLine where item=$2 and id=CALLER_PERSON)",
                "d.event=$1 and d.id in (select tt1.document from document_line as tt1 where tt1.item=$2 and tt1.id=$3)",
                "[caller.person]", 2);

        // A union's branches are separate roots that share ONE parameter list. A branch numbering names
        // over only its own $n would hand out a slot another branch already uses, so they share one count.
        // THE discriminating one: the name sits in the branch with the LOWER maximum, so a branch numbering
        // over its own $n alone would give it $2 — the slot the other branch's $2 already holds.
        check("name in the branch with the lower maximum",
                "select id from Document d where event=$1 and ref=?caller union select id from Document d where cart=$2",
                "(select d.id, d.id from document as d where d.event=$1 and d.\"ref\"=$3) union (select d.id, d.id from document as d where d.cart=$2)",
                "[caller]", 2);
        check("union takes the maximum across branches",
                "select id from Document d where event=$1 union select id from Document d where cart=$2 and ref=?caller",
                "union (select d.id, d.id from document as d where d.cart=$2 and d.\"ref\"=$3)", "[caller]", 2);
        check("union, branch maxima in the other order",
                "select id from Document d where event=$2 and ref=?caller union select id from Document d where cart=$1",
                "d.event=$2 and d.\"ref\"=$3) union (select d.id, d.id from document as d where d.cart=$1)", "[caller]", 2);
        check("union with no names is untouched",
                "select id from Document d where event=$1 union select id from Document d where cart=$2",
                "(select d.id, d.id from document as d where d.event=$1) union (select d.id, d.id from document as d where d.cart=$2)", "[]", 2);

        // WRITES. Left out of the numbering until 2026-12-07 - "an update carries parameters in clauses this
        // does not read" - so a name in a write was numbered from 1 whatever $n the statement held. Measured
        // before the fix: `update document as t1 set "ref"=$1 where t1.id=$1`.
        check("update: a name lands past the caller's $n",
                "update Document set ref=?r where id=$1",
                "update document as t1 set \"ref\"=$2 where t1.id=$1", "[r]", 1);
        check("update: the $n that sets the maximum is in the SET clause",
                "update Document set ref=$2 where id=$1 and event=?e",
                "set \"ref\"=$2 where t1.id=$1 and t1.event=$3", "[e]", 2);
        check("update: the $n that sets the maximum is inside a subquery",
                "update Document set ref=?r where person in (select id from Document where event=$2)",
                "set \"ref\"=$3 where t1.person in (select tt1.id from document as tt1 where tt1.event=$2)", "[r]", 2);
        check("delete: a name lands past the caller's $n",
                "delete Document where id=$1 and ref=?r",
                "where t1.id=$1 and t1.\"ref\"=$2", "[r]", 1);
        // And the three shapes every write the system sends today has, which must not move.
        check("update: pure $n is untouched",
                "update Document set ref=$1, event=$2 where id=$3",
                "update document as t1 set \"ref\"=$1, event=$2 where t1.id=$3", "[]", 3);
        check("update: pure ? is untouched (the legacy change sets)",
                "update Document set ref=?, event=? where id=?",
                "update document as t1 set \"ref\"=$1, event=$2 where t1.id=$3", "[]", 0);
        check("update: pure names are untouched",
                "update Document set ref=?r where id=?id",
                "update document as t1 set \"ref\"=$1 where t1.id=$2", "[r, id]", 0);

        // A UNION INSIDE A STATEMENT - a subquery operand, a CTE body. Its branches share the statement's one
        // list like every other select of it: counted before any name is numbered, wherever the maximum sits.
        check("union subquery: the name is outside it, the maximum in its second branch",
                "select id from Document where ref=?r and person in (select id from Document where event=$1 union select id from Document where cart=$2)",
                "where t1.\"ref\"=$3 and t1.person in ((select tt1.id from document as tt1 where tt1.event=$1) union (select tt1.id from document as tt1 where tt1.cart=$2))", "[r]", 2);
        check("union subquery: the name is in its first branch, the maximum in its second",
                "select id from Document where person in (select id from Document where ref=?r union select id from Document where cart=$2 and event=$1)",
                "where t1.person in ((select tt1.id from document as tt1 where tt1.\"ref\"=$3) union (select tt1.id from document as tt1 where tt1.cart=$2 and tt1.event=$1))", "[r]", 2);
        check("union CTE body: the name is in the main select, the maximum in the body's second branch",
                "with c as (select id from Document where event=$1 union select id from Document where cart=$3) select id from Document where ref=?r and event=$2",
                "with \"cte:c\" as ((select t1.id from document as t1 where t1.event=$1) union (select t1.id from document as t1 where t1.cart=$3)) select t1.id, t1.id from document as t1 where t1.\"ref\"=$4 and t1.event=$2", "[r]", 3);
        check("union CTE body: a name in each branch, and one in the main select",
                "with c as (select id from Document where ref=?a union all select id from Document where ref=?b) select id from Document where ref=?c and event=$1",
                "with \"cte:c\" as ((select t1.id from document as t1 where t1.\"ref\"=$2) union all (select t1.id from document as t1 where t1.\"ref\"=$3)) select t1.id, t1.id from document as t1 where t1.\"ref\"=$4 and t1.event=$1", "[a, b, c]", 1);
        check("? is counted across the branches of a union subquery",
                "select id from Document where event=? and person in (select id from Document where event=? union select id from Document where ref=?)",
                "where t1.event=$1 and t1.person in ((select tt1.id from document as tt1 where tt1.event=$2) union (select tt1.id from document as tt1 where tt1.\"ref\"=$3))", "[]", 0);
        checkRefused("? and a name across the branches of a union subquery are refused",
                "select id from Document where person in (select id from Document where event=? union select id from Document where ref=?r)");

        // NOT IN compiles to `not (x in ...)` - and to `not (x=any($n))` for a bare array parameter - and its
        // operand takes its slots from the statement's allocator like any other.
        check("not in a subquery: the name is outside it, the maximum inside",
                "select id from Document where ref=?r and person not in (select id from Document where event=$1)",
                "where t1.\"ref\"=$2 and not (t1.person in (select tt1.id from document as tt1 where tt1.event=$1))", "[r]", 1);
        check("not in a union subquery",
                "select id from Document where person not in (select id from Document where ref=?r union select id from Document where cart=$1)",
                "where not (t1.person in ((select tt1.id from document as tt1 where tt1.\"ref\"=$2) union (select tt1.id from document as tt1 where tt1.cart=$1)))", "[r]", 1);
        check("not in a bare parameter is membership of the array, negated",
                "select id from Document where person not in $1 and ref=?r",
                "where not (t1.person=any($1)) and t1.\"ref\"=$2", "[r]", 1);
        check("not in a list",
                "select id from Document where person not in ($2, $1, 7) and ref=?r",
                "where not (t1.person in ($2, $1, 7)) and t1.\"ref\"=$3", "[r]", 2);
        check("? is counted through a not in",
                "select id from Document where event=? and person not in (select id from Document where event=?)",
                "where t1.event=$1 and not (t1.person in (select tt1.id from document as tt1 where tt1.event=$2))", "[]", 0);

        // THE UNNAMED `?`. It had a counter of its own, per root, beside the list of names - so it collided
        // with a name in the same statement (`event=$1 and "ref"=$1` for `event=? and ref=?r`), and with
        // itself across the roots of one statement (each union branch and CTE body counted from 1).
        check("? is counted across the branches of a union",
                "select id from Document where event=? union select id from Document where ref=?",
                "where t1.event=$1) union (select t1.id, t1.id from document as t1 where t1.\"ref\"=$2)", "[]", 0);
        check("? is counted across a CTE body and the main select",
                "with c as (select id from Document where event=?) select id from Document where ref=?",
                "where t1.event=$1) select t1.id, t1.id from document as t1 where t1.\"ref\"=$2", "[]", 0);
        check("? after $n still lands past the positional block",
                "select id from Document where event=$1 and ref=?",
                "where t1.event=$1 and t1.\"ref\"=$2", "[]", 1);
        checkRefused("? and a name in one statement are refused, not given the same slot",
                "select id from Document where event=? and ref=?r");
        checkRefused("in either order",
                "select id from Document where ref=?r and event=?");
        checkRefused("and across the branches of a union",
                "select id from Document where event=? union select id from Document where ref=?r");
        checkRefused("and in a write",
                "update Document set ref=? where id=?id");

        // A LATERAL. Not a numbering case, but it is why none of the above could be checked on a statement
        // holding one: the count SQL rendered for every select had no lateral branch and threw.
        check("a select with a lateral compiles, and its names are the statement's",
                "select id from Document d, lateral (select count(id) as n from Document where event=$1 and ref=?r) x where cart=$2",
                "cross join lateral (select count(t1.id) as n from document as t1 where t1.event=$1 and t1.\"ref\"=$3) as x where d.cart=$2", "[r]", 2);

        // Places the walk for $n did not reach (found by the security review of 2026-12-07): each emitted
        // $1 for the caller's value AND for the name.
        check("a $n inside a function call is counted",
                "select id from Document where ref=?r and lower(ref)=lower($1)",
                "where t1.\"ref\"=$2 and lower(t1.\"ref\")=lower($1)", "[r]", 1);
        check("a $n under an 'as' is counted",
                "select id, $1 as x from Document where ref=?r",
                "$1 as x from document as t1 where t1.\"ref\"=$2", "[r]", 1);
        check("a $n in an aggregate's order by is counted",
                "select string_agg(ref order by $2) from Document where ref=?r",
                "where t1.\"ref\"=$3", "[r]", 2);
        check("a $n in a lateral nested in a subquery is counted",
                "select id from Document where ref=?r and person in (select id from Document d, lateral (select count(id) as n from Document where cart=$1) x)",
                "t1.cart=$1) as x)", "[r]", 1);
        check("and inside a function call in a write",
                "update Document set ref=lower($1) where id=?id",
                "set \"ref\"=lower($1) where t1.id=$2", "[id]", 1);
        // A write is one statement too: the lateral's names used to be numbered in a list of their own.
        check("a lateral inside a write shares the write's parameter list",
                "update Document set ref=?r where person in (select id from Document d, lateral (select count(id) as n from Document where cart=?q) x)",
                "t1.cart=$2) as x)", "[r, q]", 0);
        checkRefused("and ? beside a name is refused there as everywhere",
                "update Document set ref=? where person in (select id from Document d, lateral (select count(id) as n from Document where cart=?q) x)");

        System.out.println(fail == 0 ? "\nALL " + pass + " PASS" : "\n" + fail + " FAILED");
        if (fail > 0)
            throw new AssertionError(fail + " parameter numbering checks failed");
    }

    private static void checkRefused(String what, String dql) {
        try {
            ParserDomainModelReaderMock model = new ParserDomainModelReaderMock()
                    .declareFields("Document", "id,ref,event,person,cart");
            SqlCompiled compiled = ExpressionSqlCompiler.compileStatement(
                    ExpressionParser.parseStatement(dql, model), PostgresSyntax.get(), new CompilerDomainModelReaderMock());
            fail++;
            System.out.println("  FAIL " + what);
            System.out.println("         compiled instead to " + compiled.getSql());
        } catch (IllegalArgumentException e) {
            if (e.getMessage() != null && e.getMessage().contains("unnamed '?'")) {
                pass++;
                System.out.println("  ok   " + what);
            } else {
                fail++;
                System.out.println("  FAIL " + what + " — refused, but with " + e);
            }
        } catch (Throwable t) {
            fail++;
            System.out.println("  FAIL " + what + " — refused, but with " + t);
        }
    }

    private static void check(String what, String dql, String expectedSqlTail, String expectedNames, int expectedPositionalCount) {
        try {
            ParserDomainModelReaderMock model = new ParserDomainModelReaderMock()
                    .declareFields("Document", "id,ref,event,person,cart")
                    .declareFields("DocumentLine", "id,document,item");
            SqlCompiled compiled;
            if (dql.contains(" union ") || !dql.startsWith("select ")) {
                DqlStatement<?> statement = ExpressionParser.parseStatement(dql, model);
                compiled = ExpressionSqlCompiler.compileStatement(statement, PostgresSyntax.get(), new CompilerDomainModelReaderMock());
            } else {
                Select<?> select = ExpressionParser.parseSelect(dql, model);
                compiled = ExpressionSqlCompiler.compileRead(
                        select, null, ReadMode.SQL_ONLY, PostgresSyntax.get(), new CompilerDomainModelReaderMock());
            }
            boolean ok = compiled.getSql().endsWith(expectedSqlTail)
                    && compiled.getParameterNames().toString().equals(expectedNames)
                    && compiled.getPositionalParameterCount() == expectedPositionalCount;
            if (ok) {
                pass++;
                System.out.println("  ok   " + what);
            } else {
                fail++;
                System.out.println("  FAIL " + what);
                System.out.println("         sql      " + compiled.getSql());
                System.out.println("         expected ..." + expectedSqlTail);
                System.out.println("         names " + compiled.getParameterNames() + " (expected " + expectedNames
                        + "), positional " + compiled.getPositionalParameterCount() + " (expected " + expectedPositionalCount + ")");
            }
        } catch (Throwable t) {
            fail++;
            System.out.println("  FAIL " + what + " — " + t);
        }
    }
}
