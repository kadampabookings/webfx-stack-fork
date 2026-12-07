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
 * That a read-tier refusal reaches EVERY select the compiler builds, not just the statement's outermost root —
 * which is the one shape the guard's shape-read misses, and the reason {@link ClientReadTier} exists.
 *
 * <p>The guard that refuses a tier violation up front keys on the statement's single root class (the first
 * branch of a union, a {@code WithSelect}'s main select). So a back-office class named only in a CTE body or a
 * subquery, under a public main select, passes the guard — measured, with no session, against staging:
 * {@code with l as (select id from Letter) select … from Event} answered. This check pins that the compiler
 * seam catches exactly that: the Letter body is refused where it is built, while the public Event root is not.
 *
 * <p>The no-op cases are here to stay: with no provider, or no token, the compile must be what it was. Every
 * statement the system sends today is that case, and a member or back-office caller is too.
 */
public class ClientReadTierCheck {

    static int pass = 0, fail = 0;

    // The two caller-facing reasons the read policies pin, reused here so the refusal path carries a real
    // message rather than a test placeholder.
    static final String ANONYMOUS_REFUSED = "This query needs a signed-in caller";
    static final String GUEST_REFUSED = "This query needs a full account";

    public static void main(String[] args) {
        // The parser logs through Console before rethrowing; with no provider registered that logging throws a
        // ServiceConfigurationError that MASKS the real refusal. A silent provider lets the real one through.
        SingleServiceProvider.registerServiceProvider(ConsoleProvider.class, new ConsoleProvider() {
            @Override public void error(String message, Throwable error) { }
        });

        // A tier provider mirroring the two live arms: anonymous may root only `public` (Event, Organization);
        // a guest may root `public` or `g` (adds DocumentLine); everyone else (member, back office) is unrestricted
        // here. Letter stands for a back-office class neither tier may root; Person for a reviewed/scoped class
        // (safe as a root because its own rule narrows it, NOT safe as a comma-join).
        ClientReadTier.registerProvider(new ClientReadTier.Provider() {
            @Override public String refusalReason(Object domainClass, Object scopeToken) {
                String name = String.valueOf(domainClass);
                boolean isPublic = name.equals("Event") || name.equals("Organization");
                boolean isGuestReadable = isPublic || name.equals("DocumentLine");
                boolean isReviewed = name.equals("Person"); // governed elsewhere → tier skips it, like the real arms
                if (isReviewed) return null;
                if ("anonymous".equals(scopeToken)) return isPublic ? null : ANONYMOUS_REFUSED;
                if ("guest".equals(scopeToken)) return isGuestReadable ? null : GUEST_REFUSED;
                return null; // member / back office / any other tier: no tier refusal
            }
            @Override public String additionalFromRefusalReason(Object domainClass, Object scopeToken) {
                // Stricter: a comma-join entity must be freely public, for every client token.
                String name = String.valueOf(domainClass);
                boolean isPublic = name.equals("Event") || name.equals("Organization");
                return isPublic ? null : "This query may only combine public tables";
            }
        });

        // THE ORDINARY ROOTED CASE, which the guard already covers and which must still behave at the seam.
        checkCompiles("a public root compiles for an anonymous caller", "select id from Event", "anonymous");
        checkRefused ("a back-office root is refused for an anonymous caller", "select id from Letter", "anonymous");

        // THE SHAPES THE GUARD MISSES, which is the whole reason for the seam. All root the statement at a
        // readable class and reach a refused one through a non-root select the shape read never attributes.
        checkRefused ("a back-office class in a WHERE subquery is refused, though the root is public",
                      "select id from Event where id in (select id from Letter)", "anonymous");
        checkRefused ("a back-office class in a CTE body is refused, though the main select is public",
                      "with l as (select id from Letter) select id from Event", "anonymous");
        // The exact shape measured LIVE on staging: a scalar subquery in the SELECT field list.
        // `select (select count(1) from AllocationRule) from Book limit 1` answered for an anonymous caller,
        // leaking AllocationRule's row count — because the guard roots the statement at Book. Book stands in
        // for Event here (a readable root); Letter stands in for AllocationRule (a refused one).
        checkRefused ("a scalar subquery in the SELECT field list is refused (the staging example)",
                      "select (select count(1) from Letter) from Event limit 1", "anonymous");

        // TIER GRANULARITY: a `g` class is the guest's to root and not the anonymous caller's.
        checkCompiles("a g class compiles for a guest", "select id from DocumentLine", "guest");
        checkRefused ("the same g class is refused for an anonymous caller", "select id from DocumentLine", "anonymous");
        // And the guest is refused a back-office class in a CTE body just the same.
        checkRefused ("a back-office CTE body is refused for a guest too",
                      "with l as (select id from Letter) select id from DocumentLine", "guest");

        // THE COMMA-JOIN ADDITIONAL-FROM SHAPE: a second root the statement reads that gets neither the tier
        // check at the root nor the row scope. Refused unless freely public — for EVERY client token, because
        // a comma-joined entity is governed by nothing.
        checkRefused ("a back-office class comma-joined is refused (anonymous)",
                      "select l.subject from Event e, Letter l limit 50", "anonymous");
        checkRefused ("a reviewed/scoped class comma-joined is refused (anonymous) — the Person PII shape",
                      "select p.email from Event e, Person p limit 50", "anonymous");
        checkRefused ("a reviewed/scoped class comma-joined is refused for a MEMBER too — their scope is bypassed",
                      "select p.email from Event e, Person p limit 50", "member");
        checkCompiles("two public classes may be comma-joined",
                      "select o.name from Event e, Organization o limit 50", "anonymous");
        checkCompiles("a server-origin read (no token) is untouched by the additional-FROM rule",
                      "select p.email from Event e, Person p limit 50", null);

        // A UNION INSIDE A STATEMENT (a subquery operand, a CTE body). Each branch is a select of its own and
        // passes the same gate; a union is not a second way to write a subquery that is refused.
        checkCompiles("a union subquery over public classes compiles for an anonymous caller",
                      "select id from Event where id in (select id from Event where name=$1 union select id from Event where name=$2)", "anonymous");
        checkRefused ("a back-office class in a union subquery is refused, though the root is public",
                      "select id from Event where id in (select id from Letter where subject=$1 union select id from Letter where subject=$2)", "anonymous");
        checkRefused ("and when only a branch's own subquery reaches it, the other branches being public",
                      "select id from Event where id in (select id from Event union select id from Event where id in (select id from Letter))", "anonymous");
        checkRefused ("and inside exists(...)",
                      "select id from Event e where exists(select id from Letter where id=e.id union all select id from Letter where id=$1)", "anonymous");
        checkRefused ("a back-office class in a union CTE body is refused, though the main select is public",
                      "with l as (select id from Letter where subject=$1 union select id from Letter where subject=$2) select id from Event", "anonymous");
        checkRefused ("a back-office union CTE body is refused for a guest too",
                      "with l as (select id from Letter union select id from Letter where subject=$1) select id from DocumentLine", "guest");
        checkRefused ("a guest's union branch over a class that is not the guest's is refused",
                      "select id from DocumentLine where document in (select id from DocumentLine union select id from DocumentLine where id in (select id from Letter))", "guest");
        checkCompiles("a g class in a union subquery compiles for a guest",
                      "select id from DocumentLine where id in (select id from DocumentLine where item=$1 union select id from DocumentLine where item=$2)", "guest");
        checkCompiles("with no token a union subquery over a back-office class is untouched",
                      "select id from Event where id in (select id from Letter union select id from Letter where subject=$1)", null);

        // NOT IN. `x not in (...)` is `not (x in (...))`, the two terms `!(x in (...))` always built - so its
        // subquery is a select like any other and passes the same gate. Pinned because a `not in` operand
        // that skipped the gate would answer, one probe at a time, what the class holds.
        checkRefused ("a back-office class in a not-in subquery is refused, though the root is public",
                      "select id from Event where id not in (select id from Letter)", "anonymous");
        checkRefused ("and in a branch of a not-in union subquery",
                      "select id from Event where id not in (select id from Letter where subject=$1 union select id from Letter where subject=$2)", "anonymous");
        checkRefused ("and for a guest",
                      "select id from DocumentLine where id not in (select id from Letter where subject=$1)", "guest");
        checkCompiles("a not-in subquery over a public class compiles for an anonymous caller",
                      "select id from Event where id not in (select id from Event where name=$1)", "anonymous");
        checkCompiles("with no token a not-in subquery over a back-office class is untouched",
                      "select id from Event where id not in (select id from Letter)", null);

        // NON-TIER CALLERS ARE UNTOUCHED: a member token refuses nothing at the root.
        checkCompiles("a member may root a back-office class", "select id from Letter", "member");
        checkCompiles("a member may run the CTE the anonymous caller could not",
                      "with l as (select id from Letter) select id from Event", "member");

        // THE NO-OP INVARIANTS: no token and no provider both compile the refused statement unchanged.
        checkCompiles("with no token the tier seam does not fire",
                      "with l as (select id from Letter) select id from Event", null);
        ClientReadTier.registerProvider(null);
        checkCompiles("with no provider the tier seam does not fire",
                      "select id from Letter", "anonymous");

        System.out.println(fail == 0 ? "\nALL " + pass + " PASS" : "\n" + fail + " FAILED");
        if (fail > 0)
            throw new AssertionError(fail + " read-tier seam checks failed");
    }

    private static ParserDomainModelReaderMock model() {
        return new ParserDomainModelReaderMock()
                .declareFields("Event", "id,name")
                .declareFields("Letter", "id,subject")
                .declareFields("Organization", "id,name")
                .declareFields("Person", "id,email,organization")
                .declareFields("DocumentLine", "id,document,item");
    }

    private static CompilerDomainModelReaderMock compilerModel() {
        return new CompilerDomainModelReaderMock();
    }

    private static void checkCompiles(String what, String dql, Object scopeToken) {
        try {
            DqlStatement<?> statement = ExpressionParser.parseStatement(dql, model());
            ExpressionSqlCompiler.compileRead(
                statement, scopeToken, ReadMode.SQL_ONLY, PostgresSyntax.get(), compilerModel());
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
        } catch (ClientReadTierException e) {
            pass++;
            System.out.println("  ok   " + what + " (refused " + e.getDomainClassName() + ": " + e.getMessage() + ")");
        } catch (Throwable t) {
            fail++;
            System.out.println("  FAIL " + what + " — refused, but with " + t);
        }
    }
}
