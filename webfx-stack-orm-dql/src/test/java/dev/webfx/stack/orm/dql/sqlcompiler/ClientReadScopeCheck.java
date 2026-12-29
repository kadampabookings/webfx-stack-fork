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
 * That a scope condition reaches every select in a statement, not just the outermost one.
 *
 * <p>This is the claim the mechanism rests on. Scope injected only at the top would leave a subquery as the
 * way round it, and subqueries are the reason the question came up: the read inventory shows client
 * statements reading through {@code exists(…)} and {@code in (select …)} in ninety-odd places. Injecting
 * where the compiler builds each select makes the reach structural — there is one place a select is built —
 * rather than a list of constructs someone has to keep complete.
 *
 * <p>The unscoped case is here to stay: with no provider, or no token, the SQL must be byte-identical to
 * what it was. Every statement the system sends today is that case.
 */
public class ClientReadScopeCheck {

    static int pass = 0, fail = 0;

    public static void main(String[] args) {
        // The parser logs through Console before rethrowing, and with no provider registered that logging
        // throws a ServiceConfigurationError of its own - which MASKS every parse refusal as "cannot
        // instantiate ConsoleProvider". A silent provider lets the real exception through.
        SingleServiceProvider.registerServiceProvider(ConsoleProvider.class, new ConsoleProvider() {
            @Override public void error(String message, Throwable error) { }
        });

        // A provider that scopes Document only, so the checks can also show it leaves other entities alone.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Document".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("organization=" + scopeToken, domainClass, model())
                : null);

        check("no token: unchanged", "select id from Document d where event=$1", null,
              "select d.id, d.id from document as d where d.event=$1");

        check("the root select is scoped", "select id from Document d where event=$1", 5,
              "select d.id, d.id from document as d where (d.event=$1) and (d.organization=5)");

        check("a select with no where of its own is still scoped", "select id from Document d", 5,
              "select d.id, d.id from document as d where (d.organization=5)");

        // THE CALLER'S OWN FILTER, which is the half this check did not cover until 2026-11-29. Every case
        // above uses a single-term filter, and a single term regroups the same either way — so the defect
        // below survived a file written to pin exactly this class of defect.
        //
        // `and` binds tighter than `or`, so appending `and (scope)` to a filter with a top-level `or` gives
        // `A or (B and scope)`: the scope constrains the LAST DISJUNCT ONLY. Since the caller writes the
        // whole statement, `where <anything> or <anything>` then reads the entire table through any scope.
        // Measured on the real compiler, not reasoned about: it emitted
        // `where d.event!=0 or d.event=0 and (...)` before this was fixed.
        check("a caller filter with a top-level or is parenthesised, so the scope binds all of it",
              "select id from Document d where event=$1 or event=$2", 5,
              "select d.id, d.id from document as d where (d.event=$1 or d.event=$2) and (d.organization=5)");

        // The same statement with no token must stay exactly as the caller wrote it: the parentheses are
        // there to protect the scope, so with no scope to protect they would be noise on every query the
        // server compiles.
        check("and is left alone when there is no scope to protect", "select id from Document d where event=$1 or event=$2", null,
              "select d.id, d.id from document as d where d.event=$1 or d.event=$2");

        // A filter whose or sits inside a function call has no top-level or and needs no help, but it must
        // not be mangled either.
        check("a nested or is unaffected",
              "select id from Document d where event=$1 and (ref=$2 or ref=$3)", 5,
              "select d.id, d.id from document as d where (d.event=$1 and (d.\"ref\"=$2 or d.\"ref\"=$3)) and (d.organization=5)");

        // The one that matters: the subquery is a Document read too, and it gets the same condition.
        check("a subquery selecting the same entity is scoped as well",
              "select id from DocumentLine dl where document in (select id from Document d where event=$1)", 5,
              "select dl.id, dl.id from document_line as dl where dl.document in (select d.id from document as d where (d.event=$1) and (d.organization=5))");

        // A UNION as the subquery: every branch is a Document read and every branch gets the condition. A
        // branch left out would be the caller's way round it - `in (select <mine> union select <anyone's>)`.
        check("every branch of a union subquery is scoped",
              "select id from DocumentLine dl where document in (select id from Document d where event=$1 union select id from Document d where event=$2)", 5,
              "select dl.id, dl.id from document_line as dl where dl.document in ((select d.id from document as d where (d.event=$1) and (d.organization=5)) union (select d.id from document as d where (d.event=$2) and (d.organization=5)))");
        check("a branch with no where of its own is scoped too (union all)",
              "select id from DocumentLine dl where document in (select id from Document d where event=$1 union all select id from Document d)", 5,
              "select dl.id, dl.id from document_line as dl where dl.document in ((select d.id from document as d where (d.event=$1) and (d.organization=5)) union all (select d.id from document as d where (d.organization=5)))");
        check("and so are the branches of a union inside exists(...)",
              "select id from DocumentLine dl where exists(select id from Document d where event=$1 union select id from Document d where ref=$2)", 5,
              "select dl.id, dl.id from document_line as dl where exists((select d.id, d.id from document as d where (d.event=$1) and (d.organization=5)) union (select d.id, d.id from document as d where (d.\"ref\"=$2) and (d.organization=5)))");
        check("every branch of a union CTE body is scoped",
              "with c as (select id from Document d where event=$1 union select id from Document d where ref=$2) select id from DocumentLine dl where document=$3", 5,
              "with \"cte:c\" as ((select d.id from document as d where (d.event=$1) and (d.organization=5)) union (select d.id from document as d where (d.\"ref\"=$2) and (d.organization=5))) select dl.id, dl.id from document_line as dl where dl.document=$3");
        check("with no token a union subquery is the union of what its branches always compiled to",
              "select id from DocumentLine dl where document in (select id from Document d where event=$1 union select id from Document d where event=$2)", null,
              "select dl.id, dl.id from document_line as dl where dl.document in ((select d.id from document as d where d.event=$1) union (select d.id from document as d where d.event=$2))");
        check("a union subquery's own order by is the union's, by output column",
              "select id from DocumentLine dl where document in (select id from Document d where event=$1 union select id from Document d where event=$2 order by id)", 5,
              "select dl.id, dl.id from document_line as dl where dl.document in ((select d.id from document as d where (d.event=$1) and (d.organization=5)) union (select d.id from document as d where (d.event=$2) and (d.organization=5)) order by 1)");
        // A subquery operand's SQL does not carry its 'as' names, so a key naming one is emitted by position.
        check("and may name an alias of the first branch",
              "select id from DocumentLine dl where document in (select id, ref as r from Document d where event=$1 union select id, ref as r from Document d where event=$2 order by r desc)", 5,
              "select dl.id, dl.id from document_line as dl where dl.document in ((select d.id, d.\"ref\" from document as d where (d.event=$1) and (d.organization=5)) union (select d.id, d.\"ref\" from document as d where (d.event=$2) and (d.organization=5)) order by 2 desc)");
        checkRefused("a key that is no column of the union is refused, as at the top level",
              "select id from DocumentLine dl where document in (select id from Document d where event=$1 union select id from Document d where event=$2 order by ref)", 5);
        checkStatementParseRefused("the branches of a nested union must select the same class, as at the top level",
              "select id from DocumentLine dl where document in (select id from Document union select id from Person)");
        checkStatementParseRefused("and so must the branches of a union CTE body",
              "with c as (select id from Document union select id from Person) select id from DocumentLine");

        // And an entity the provider does not scope is left exactly as it was.
        check("an unscoped entity is untouched", "select id from DocumentLine dl where document=$1", 5,
              "select dl.id, dl.id from document_line as dl where dl.document=$1");

        // THE SECOND INJECTION POINT. A table reached through a dot path gets no select of its own, so the
        // condition added to every select never reaches it: d.person.email reads a Person through a join.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("organization=" + scopeToken, domainClass, model())
                : null);

        check("a table reached by a join is scoped in its ON clause",
              "select id from Document d where person.email=$1", 5,
              "select d.id, d.id from document as d join person j2 on j2.id=d.person_id and (j2.organization=5) where j2.email=$1");

        check("with no token, the join is written exactly as before",
              "select id from Document d where person.email=$1", null,
              "select d.id, d.id from document as d join person j2 on j2.id=d.person_id where j2.email=$1");

        // THE CORRELATION TERM. The rule for Person is not a column test - a person is readable because they
        // booked one of the events in scope - so the condition has to point back at the person row it is
        // filtering. 'this' is that pointer, and the alias it needs is the one the compiler chose for the
        // OUTER select, which the subquery's own build does not know.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("exists(select Document where event=" + scopeToken + " and person=this)", domainClass, model())
                : null);

        check("'this' correlates a scope subquery back to the scoped row",
              "select id from Person p where email=$1", 5,
              "select p.id, p.id from person as p where (p.email=$1) and (exists(select tt1.id from document as tt1 where tt1.event=5 and tt1.person_id=p.id))");

        check("'this' still correlates when the scoped row is reached by a join",
              "select id from Document d where person.email=$1", 5,
              "select d.id, d.id from document as d join person j2 on j2.id=d.person_id and (exists(select tt1.id from document as tt1 where tt1.event=5 and tt1.person_id=j2.id)) where j2.email=$1");

        // The rule as it will really be written: the events in scope arrive as ONE array parameter rather
        // than being pasted in as a literal, and it has to be a named one - a server-authored rule cannot
        // know how many positional slots the client's own statement already took.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("exists(select Document where event in ?scopeEvents and person=this)", domainClass, model())
                : null);

        check("the rule as it will be written: an array parameter and a correlation",
              "select id from Person p where email=$1", 5,
              "select p.id, p.id from person as p where (p.email=$1) and (exists(select tt1.id from document as tt1 where tt1.event=any($2) and tt1.person_id=p.id))");

        // THE KEYWORD FORM, which is what a rule will really be written with: a term the client cannot
        // forge, not a name in the channel the client fills. `in` has to read it as an ARRAY - a scalar
        // `in ($n)` cannot be bound an array by the driver, so this is a runtime bind failure if the
        // compiler does not know the term supplies many values.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("exists(select Document where event in CALLER_GRANTED_EVENTS and person=this)", domainClass, model())
                : null);

        check("the array-valued caller term compiles to = any(), not in ()",
              "select id from Person p where email=$1", 5,
              "select p.id, p.id from person as p where (p.email=$1) and (exists(select tt1.id from document as tt1 where tt1.event=any($2) and tt1.person_id=p.id))");

        // The bare form is only for a term that supplies MANY values. A scalar one on that path, or a plain
        // column, is a mistake that used to be a parse error and must stay one - otherwise the widening
        // needed for the line above would cost every statement in the system the error it used to get.
        checkParseRefused("a scalar caller term may not take the bare 'in' path", "id in CALLER_PERSON");
        checkParseRefused("a column may not either", "id in organization");
        checkParses("a parameter still may", "id in $1");
        checkParses("and so does a list", "id in (1, 2)");
        // `not in` takes the same right sides as `in`, and refuses the same ones.
        checkParseRefused("nor may a scalar caller term take the bare 'not in' path", "id not in CALLER_PERSON");
        checkParseRefused("nor a column", "id not in organization");
        checkParses("not in a parameter parses", "id not in $1");
        checkParses("and not in a list", "id not in (1, 2)");

        // No scope inside a scope. The condition above reads Document, and Document is scoped too - but the
        // condition is server-authored and already says what it means, so it is applied as written. Without
        // this, a pair of conditions that reach each other would recurse until the stack gave out.
        ClientReadScope.registerProvider((domainClass, scopeToken) -> {
            String name = String.valueOf(domainClass);
            if ("Person".equals(name))
                return ExpressionParser.parseExpression("exists(select Document where person=this)", domainClass, model());
            if ("Document".equals(name))
                return ExpressionParser.parseExpression("exists(select Person where document=this)", domainClass, model());
            return null;
        });

        check("a condition is not scoped again by the entity it reads",
              "select id from Person p where email=$1", 5,
              "select p.id, p.id from person as p where (p.email=$1) and (exists(select tt1.id from document as tt1 where tt1.person_id=p.id))");

        // THE OWNERSHIP FORM, which is what the FRONT OFFICE needs and the back office does not. A
        // front-office caller holds no grants, so CALLER_GRANTED_* arrive empty and every scoping arm is
        // false for every row - their rule has to say "yours" instead of "in scope". The system already
        // defines that, in accountCanAccessPersonOrders, whose body is
        // `p?.frontendAccount=a or p?.accountPerson?.frontendAccount=a` - but not in a form that can be
        // injected: the second arm is a two-hop PATH, a path registers a join, and that is what
        // compileScopeCondition refuses by name. Re-expressed here with the hop moved inside a
        // subquery, so both arms read a local column of the scoped row and neither navigates.
        //
        // `in (select ...)` rather than `exists(...)`: the subquery is UNCORRELATED - which people an
        // account has does not depend on the row being filtered - so it needs no `this`, and `this.field`
        // is a grammar nothing has asked for. These two checks are what says that form survives both
        // injection points; only exists(...) had been shown to, and "it is a subquery too" is the kind of
        // reasoning that shipped `event.state = text` to production.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression(
                    "frontendAccount=CALLER_ACCOUNT or accountPerson in (select id from Person where frontendAccount=CALLER_ACCOUNT)",
                    domainClass, model())
                : null);

        // THE JOIN POINT: it parenthesises what it injects (SqlBuild emits " and (" + scopePredicate + ")"),
        // so the two arms stay one term inside the ON clause. The subquery arm registers nothing on the outer
        // build - its table goes in its own FROM as tt1 - so compileScopeCondition does not refuse it.
        check("the ownership rule, subquery arm and all, survives a table reached by a join",
              "select id from Document d where person.email=$1", 5,
              "select d.id, d.id from document as d join person j2 on j2.id=d.person_id"
            + " and (j2.frontend_account_id=$2 or j2.account_person_id in"
            + " (select tt1.id from person as tt1 where tt1.frontend_account_id=$2))"
            + " where j2.email=$1");

        // THE ROOT POINT DOES NOT, AND THIS CHECK FAILS UNTIL IT DOES. It appends the condition with the
        // separator " and " and nothing else (ExpressionSqlCompiler, the compileExpression call after
        // CompilationContext.enterScopeCondition), so a rule with a top-level `or` is mis-grouped: `where <caller's filter> and A or B`
        // is read by SQL as `(<caller's filter> and A) or B`, and every row satisfying B comes back whether
        // or not it satisfied the caller. Not a disclosure for THIS rule - both arms are ownership - but the
        // caller's own query silently stops meaning what it says, and on the back-office document rule
        // (`event = any(...) or organization = any(...)`) it returns a whole granted organisation's rows to a
        // statement that asked for one person's.
        //
        // Every rule checked above is a single term - one `=`, one exists(...) - which is why nothing caught
        // this. Two of the three rules the catalogue has written down are not.
        //
        // The expectation below is the CORRECT sql, parenthesised the way the join point already does it.
        check("the ownership rule is parenthesised at the root, so the caller's own filter still binds",
              "select id from Person p where email=$1", 5,
              "select p.id, p.id from person as p where (p.email=$1)"
            + " and (p.frontend_account_id=$2 or p.account_person_id in"
            + " (select tt1.id from person as tt1 where tt1.frontend_account_id=$2))");

        // THE CLAUSE THE ROOT POINT NOW BORROWS. Parenthesising means compiling the condition to text
        // first, and compileToScratchSqlText does that by swapping the HAVING builder out, compiling into
        // a fresh one, and putting the original back. The join point has used that method for a while, but
        // only ever for a predicate on a joined table - a root-level condition on a GROUPED statement is
        // new, and the failure modes are quiet ones: a statement that loses its own `having`, or one that
        // grows an empty ` having ` and stops parsing. Both shapes are checked, with a two-arm rule so the
        // parentheses are in play at the same time.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Document".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("organization=" + scopeToken + " or event=99", domainClass, model())
                : null);

        check("a scoped statement keeps its own having",
              "select organization, count(1) from Document d where event=$1 group by organization having count(1)>2", 5,
              "select min(d.id), min(d.organization), count(1) from document as d"
            + " where (d.event=$1) and (d.organization=5 or d.event=99)"
            + " group by d.organization having count(1)>2");

        check("and a grouped statement with no having does not grow one",
              "select organization, count(1) from Document d where event=$1 group by organization", 5,
              "select min(d.id), min(d.organization), count(1) from document as d"
            + " where (d.event=$1) and (d.organization=5 or d.event=99)"
            + " group by d.organization");

        // THE SAME REWRITE FOR THE FRONT-OFFICE DOCUMENT RULE, which the catalogue states as
        // accountCanAccessPersonOrders(CALLER_ACCOUNT, person) and which therefore navigates
        // Document -> Person -> Person. Anchored on document's own person_id instead, the whole ownership
        // test moves inside the subquery and the scoped row contributes one local column.
        //
        // Two subqueries deep, which is fine and worth having a check for: scope-inside-scope is off for the
        // whole build tree (compilingScopeCondition delegates to the top parent), so neither level is scoped
        // again by the entity it reads.
        //
        // It also has no top-level `or`, so it PASSES at the root today - which is the other half of why the
        // missing parentheses went unnoticed. A single-term rule cannot show the defect.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Document".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression(
                    "person in (select id from Person where frontendAccount=CALLER_ACCOUNT"
                  + " or accountPerson in (select id from Person where frontendAccount=CALLER_ACCOUNT))",
                    domainClass, model())
                : null);

        check("the front-office document rule, re-expressed, needs no navigation",
              "select id from Document d where event=$1", 5,
              "select d.id, d.id from document as d where (d.event=$1)"
            + " and (d.person_id in (select tt1.id from person as tt1 where tt1.frontend_account_id=$2"
            + " or tt1.account_person_id in (select ttt1.id from person as ttt1 where ttt1.frontend_account_id=$2)))");

        // And outside a condition the term has no referent, so it is refused rather than compiled to
        // something plausible. No client statement can carry it - scope conditions are server-authored -
        // but a provider that returned a bare 'this' would otherwise emit a silently wrong column.
        ClientReadScope.registerProvider((domainClass, scopeToken) -> null);
        checkRefused("'this' outside a scope condition is refused",
              "select id from Person p where id=this", 5);

        // ALIASES THE CALLER CHOOSES. The caller writes the statement, so the caller names its rows - and SQL
        // resolves a name to the innermost select declaring it. A scope condition correlates its subquery
        // to the row it filters by emitting that row's alias INSIDE the subquery, so an alias of the
        // subquery's own with the same spelling takes the reference: the correlation then compares the
        // subquery's row with itself and no longer depends on the row being scoped. Until 2026-12-07 the
        // subquery's generated alias came from its depth alone (tt1), so the caller only had to write it.
        // Measured on the compiler before the fix: `... tt1.person_id=tt1.id`.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("exists(select Document where event=" + scopeToken + " and person=this)", domainClass, model())
                : null);

        check("a caller alias spelled like a generated one does not capture 'this'",
              "select id from Person tt1 where email=$1", 5,
              "select tt1.id, tt1.id from person as tt1 where (tt1.email=$1) and (exists(select tt2.id from document as tt2 where tt2.event=5 and tt2.person_id=tt1.id))");

        check("nor when the scoped row is reached by a join from that alias",
              "select id from Document tt1 where person.email=$1", 5,
              "select tt1.id, tt1.id from document as tt1 join person j2 on j2.id=tt1.person_id and (exists(select tt2.id from document as tt2 where tt2.event=5 and tt2.person_id=j2.id)) where j2.email=$1");

        // The same capture from the other side: a RULE that names its own alias, against a caller who
        // happens to use that name for the scoped row - which no caller has to be hostile to do, `p` for a
        // person being what everybody writes. The rule's alias is emitted under a generated one instead.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("exists(select Document p where event=" + scopeToken + " and person=this)", domainClass, model())
                : null);

        check("a rule's own alias gives way to the caller's alias for the scoped row",
              "select id from Person p where email=$1", 5,
              "select p.id, p.id from person as p where (p.email=$1) and (exists(select tt1.id from document as tt1 where tt1.event=5 and tt1.person_id=p.id))");

        check("and is emitted as written when nothing else has that name",
              "select id from Person q where email=$1", 5,
              "select q.id, q.id from person as q where (q.email=$1) and (exists(select p.id from document as p where p.event=5 and p.person_id=q.id))");

        // And two that are not about scope at all. "Is a join" used to be "the alias starts with j", so a
        // caller's own alias beginning with j was left out of the FROM clause altogether; and a caller alias
        // spelled like the next join alias was overwritten by it.
        ClientReadScope.registerProvider((domainClass, scopeToken) -> null);
        check("a caller alias beginning with j is still a table of the FROM clause",
              "select id from Person joe where email=$1", null,
              "select joe.id, joe.id from person as joe where joe.email=$1");

        check("a caller alias spelled like a join alias is not reused for a join",
              "select id from Document j2 where person.email=$1", null,
              "select j2.id, j2.id from document as j2 join person j3 on j3.id=j2.person_id where j3.email=$1");

        // THE SAME NAME IN ANOTHER CASE. An alias is emitted unquoted and Postgres folds it to lower case, so J2
        // and j2 are one name to it, whatever Java says. Compared as spelled until 2026-12-29: the first two
        // failed in Postgres ("specified more than once"), and in the next three a correlation bound to the
        // subquery's own row - in a rule, that is the capture above, one capital letter away.
        check("a caller alias in capitals still keeps its name from a join",
              "select id from Document J2 where person.email=$1", null,
              "select J2.id, J2.id from document as J2 join person j3 on j3.id=J2.person_id where j3.email=$1");
        check("two aliases of one select differing by case are two tables",
              "select id from Document P, Document p where event=$1", null,
              "select P.id, P.id from document as P, document as t2 where P.event=$1");
        check("and a subquery's is not its enclosing select's",
              "select id from Person P where exists(select Document p where event=$1)", null,
              "select P.id, P.id from person as P where exists(select tt1.id from document as tt1 where tt1.event=$1)");
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("exists(select Document where event=" + scopeToken + " and person=this)", domainClass, model())
                : null);
        check("a caller alias in capitals spelled like a generated one does not capture 'this'",
              "select id from Person TT1 where email=$1", 5,
              "select TT1.id, TT1.id from person as TT1 where (TT1.email=$1) and (exists(select tt2.id from document as tt2 where tt2.event=5 and tt2.person_id=TT1.id))");
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("exists(select Document p where event=" + scopeToken + " and person=this)", domainClass, model())
                : null);
        check("nor does a rule's own alias take the caller's in capitals",
              "select id from Person P where email=$1", 5,
              "select P.id, P.id from person as P where (P.email=$1) and (exists(select tt1.id from document as tt1 where tt1.event=5 and tt1.person_id=P.id))");
        ClientReadScope.registerProvider((domainClass, scopeToken) -> null);
        check("a caller alias in capitals does not shadow the generated one around it",
              "select id from Person where exists(select Document T1 where event=$1)", null,
              "select t1.id, t1.id from person as t1 where exists(select tt1.id from document as tt1 where tt1.event=$1)");

        checkRefused("two aliases Postgres would cut to the same 63 characters are refused",
              "select id from Person aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaax where exists(select id from Document aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaay where event=$1)", null);
        // The names around a lateral, which has no parent build: pinned on the real model in dql-sql-corpus.

        // AN ALIAS WRITTEN ON A DOT PATH. `d.[person as d]` named the person join `d`, the select's own alias,
        // and every column emitted for the document row from then on went to the person row - including the
        // scope condition, which is compiled after the caller's where. Measured before the fix: a rule
        // scoping Document by organization came out as `(j3.organization=5)`, a test on the PERSON.
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Document".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("organization=" + scopeToken, domainClass, model())
                : null);
        checkRefused("a dot-path alias cannot take the name of the select's own alias",
              "select id from Document d where d.[person as d].email=$1", 5);
        ClientReadScope.registerProvider((domainClass, scopeToken) -> null);

        // A LATERAL SUBQUERY HAS NO PARENT BUILD, so nothing it shares with the rest of its statement comes
        // through the parent chain: it comes through the statement's CompilationContext (2026-12-07).
        // The aliases the statement's author wrote are one of those things. Kept per root build before, so
        // the lateral below numbered its own table t1 under the outer t1 and shadowed it.
        check("a lateral's generated alias avoids an alias written outside it",
              "select id from Document t1, lateral (select count(id) as n from Document where event=$1) x where organization=$2", null,
              "select t1.id, t1.id from document as t1 cross join lateral (select count(t2.id) as n from document as t2 where t2.event=$1) as x where t1.organization=$2");
        // The scope condition being compiled is NOT one of them. A lateral inside a rule is scoped like any
        // select, and 'this' is refused in it: it numbers its tables from t1 again, so a 'this' emitting the
        // scoped row's alias t1 would name the lateral's own table (measured: `t1.person_id=t1.id`).
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("id in (select person from Document dd, lateral (select count(id) as n from Document where ref='a') x)", domainClass, model())
                : ExpressionParser.parseExpression("organization=" + scopeToken, domainClass, model()));
        check("a lateral inside a scope rule is itself scoped",
              "select id from Person where email=$1", 5,
              "select t1.id, t1.id from person as t1 where (t1.email=$1) and (t1.id in (select dd.person_id from document as dd cross join lateral (select count(t1.id) as n from document as t1 where (t1.\"ref\"='a') and (t1.organization=5)) as x))");
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Person".equals(String.valueOf(domainClass))
                ? ExpressionParser.parseExpression("id in (select person from Document dd, lateral (select count(id) as n from Document where person=this) x)", domainClass, model())
                : null);
        checkRefused("and 'this' is refused in it, rather than naming the lateral's own table",
              "select id from Person where email=$1", 5);
        ClientReadScope.registerProvider((domainClass, scopeToken) -> null);

        // ONE CONDITION, ONCE PER ROW. Attendance's and DocumentLine's rules follow the path to the booking, and
        // Document has the same rule of its own: a statement reading all three carried three copies on one
        // document row, which changes no result and ruins Postgres's estimates (28 s for a page that takes 1).
        // See SqlBuild.isRequiredByWhere for the three conditions; each has its case below.
        ClientReadScope.registerProvider((domainClass, scopeToken) -> {
            String rule = "DocumentLine".equals(String.valueOf(domainClass)) ? "document.organization=" + scopeToken
                        : "Document".equals(String.valueOf(domainClass)) ? "organization=" + scopeToken : null;
            return rule == null ? null : ExpressionParser.parseExpression(rule, domainClass, model());
        });
        check("a condition the WHERE requires is not repeated in an inner join's ON",
              "select id from DocumentLine dl where document.ref=$1", 5,
              "select dl.id, dl.id from document_line as dl join document j2 on j2.id=dl.document_id where (j2.\"ref\"=$1) and (j2.organization=5)");
        check("a rule reached alone is still written",
              "select id from DocumentLine dl where item=$1", 5,
              "select dl.id, dl.id from document_line as dl join document j2 on j2.id=dl.document_id where (dl.item=$1) and (j2.organization=5)");
        ClientReadScope.registerProvider((domainClass, scopeToken) -> {
            String rule = "DocumentLine".equals(String.valueOf(domainClass)) ? "document?.organization=" + scopeToken
                        : "Document".equals(String.valueOf(domainClass)) ? "organization=" + scopeToken : null;
            return rule == null ? null : ExpressionParser.parseExpression(rule, domainClass, model());
        });
        check("under a left join the ON keeps its copy (only a rule written with ?. gets there)",
              "select id, document?.ref from DocumentLine dl", 5,
              "select dl.id, dl.id, j2.\"ref\" from document_line as dl left join document j2 on j2.id=dl.document_id and (j2.organization=5) where (j2.organization=5)");
        check("the client writing the condition's own text removes nothing",
              "select id from Document d where organization=5", 5,
              "select d.id, d.id from document as d where (d.organization=5) and (d.organization=5)");
        ClientReadScope.registerProvider((domainClass, scopeToken) ->
            "Document".equals(String.valueOf(domainClass)) ? ExpressionParser.parseExpression("organization=" + scopeToken, domainClass, model()) : null);
        check("nor from a join's ON",
              "select id from DocumentLine dl where document.organization=5", 5,
              "select dl.id, dl.id from document_line as dl join document j2 on j2.id=dl.document_id and (j2.organization=5) where j2.organization=5");
        ClientReadScope.registerProvider((domainClass, scopeToken) -> null);

        // THE GATE. Every table a statement reads is asked about in one place, SqlBuild.admitToFrom - tier
        // check and scope condition both - and a build refuses to render SQL for a table that did not come
        // through it. So a way into the FROM clause added later without a decision is an error, not a table
        // read with no scope. Shown on a build whose root was never admitted.
        try {
            new dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlBuild(null, new dev.webfx.stack.orm.dql.sqlcompiler.sql.CompilationContext(null, 0),
                "Document", null, dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlClause.SELECT, PostgresSyntax.get(), compilerModel()).toSql();
            fail++;
            System.out.println("  FAIL a table that was not admitted is not rendered - it compiled");
        } catch (IllegalStateException e) {
            if (e.getMessage().contains("was not admitted")) {
                pass++;
                System.out.println("  ok   a table that was not admitted is not rendered");
            } else {
                fail++;
                System.out.println("  FAIL a table that was not admitted is not rendered — " + e);
            }
        }

        // compileRead is the entry point every scoped read goes through. A write handed to it used to fail on a
        // cast; it is refused by name, so that "it happened not to compile" is never what stops one.
        checkRefused("a write is not compiled as a read", "update Document set ref=1 where id=1", 5);
        checkRefused("a delete is not compiled as a read", "delete Document where id=1", 5);

        System.out.println(fail == 0 ? "\nALL " + pass + " PASS" : "\n" + fail + " FAILED");
        if (fail > 0)
            throw new AssertionError(fail + " scope injection checks failed");
    }

    /**
     * Document.person declared foreign up front, because the mock otherwise learns FK-ness lazily - the
     * first dot navigation registers it - so the same field compiled to "person" in one check and
     * "person_id" in another depending on which ran first.
     */
    private static CompilerDomainModelReaderMock compilerModel() {
        return new CompilerDomainModelReaderMock()
                .declareAsForeignField("Document", "person")
                .declareAsForeignField("Person", "frontendAccount")
                .declareAsForeignField("Person", "accountPerson");
    }

    private static ParserDomainModelReaderMock model() {
        return new ParserDomainModelReaderMock()
                .declareFields("Document", "id,ref,event,person,organization")
                .declareFields("Person", "id,email,organization,document,frontendAccount,accountPerson")
                .declareFields("DocumentLine", "id,document,item");
    }

    private static void checkParseRefused(String what, String expression) {
        try {
            ExpressionParser.parseExpression(expression, "Person", model());
            fail++;
            System.out.println("  FAIL " + what + " — parsed instead of being refused");
        } catch (Throwable t) {
            // The parser wraps what a builder throws, so the refusal is looked for in the cause chain
            // rather than at the top: catching IllegalArgumentException alone reports every real refusal
            // as the wrong kind of failure.
            if (isCausedByIllegalArgument(t)) {
                pass++;
                System.out.println("  ok   " + what);
            } else {
                fail++;
                System.out.println("  FAIL " + what + " — refused, but with " + t);
            }
        }
    }

    private static void checkStatementParseRefused(String what, String dql) {
        try {
            ExpressionParser.parseStatement(dql, model());
            fail++;
            System.out.println("  FAIL " + what + " — parsed instead of being refused");
        } catch (Throwable t) {
            if (isCausedByIllegalArgument(t)) {
                pass++;
                System.out.println("  ok   " + what);
            } else {
                fail++;
                System.out.println("  FAIL " + what + " — refused, but with " + t);
            }
        }
    }

    private static boolean isCausedByIllegalArgument(Throwable t) {
        for (Throwable cause = t; cause != null; cause = cause.getCause())
            if (cause instanceof IllegalArgumentException)
                return true;
        return false;
    }

    private static void checkParses(String what, String expression) {
        try {
            ExpressionParser.parseExpression(expression, "Person", model());
            pass++;
            System.out.println("  ok   " + what);
        } catch (Throwable t) {
            fail++;
            System.out.println("  FAIL " + what + " — " + t);
        }
    }

    private static void checkRefused(String what, String dql, Object scopeToken) {
        try {
            DqlStatement<?> statement = ExpressionParser.parseStatement(dql, model());
            SqlCompiled compiled = ExpressionSqlCompiler.compileRead(
                statement, scopeToken, ReadMode.SQL_ONLY, PostgresSyntax.get(), compilerModel());
            fail++;
            System.out.println("  FAIL " + what);
            System.out.println("         compiled instead to " + compiled.getSql());
        } catch (IllegalArgumentException e) {
            pass++;
            System.out.println("  ok   " + what);
        } catch (Throwable t) {
            fail++;
            System.out.println("  FAIL " + what + " — refused, but with " + t);
        }
    }

    private static void check(String what, String dql, Object scopeToken, String expectedSql) {
        try {
            DqlStatement<?> statement = ExpressionParser.parseStatement(dql, model());
            SqlCompiled compiled = ExpressionSqlCompiler.compileRead(
                statement, scopeToken, ReadMode.SQL_ONLY, PostgresSyntax.get(), compilerModel());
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
            System.out.println("  FAIL " + what + " — " + t);
        }
    }
}
