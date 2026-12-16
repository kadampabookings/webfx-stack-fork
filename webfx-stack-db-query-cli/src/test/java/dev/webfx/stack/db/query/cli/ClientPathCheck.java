package dev.webfx.stack.db.query.cli;

import dev.webfx.platform.async.AsyncResult;
import dev.webfx.platform.async.Handler;
import dev.webfx.stack.com.bus.Bus;
import dev.webfx.stack.com.bus.BusHook;
import dev.webfx.stack.com.bus.DeliveryOptions;
import dev.webfx.stack.com.bus.Message;
import dev.webfx.stack.com.bus.Registration;
import dev.webfx.stack.db.query.QueryArgument;
import dev.webfx.stack.db.query.spi.QueryServiceProvider;
import dev.webfx.stack.db.query.spi.impl.LocalQueryServiceProvider;
import dev.webfx.stack.db.query.spi.impl.remote.LocalOrRemoteQueryServiceProvider;
import dev.webfx.stack.db.query.spi.impl.remote.RemoteQueryServiceProvider;

import static dev.webfx.stack.db.query.cli.Checks.check;
import static dev.webfx.stack.db.query.cli.Checks.report;
import static dev.webfx.stack.db.query.cli.Checks.section;

/**
 * The property everything else in this tool rests on: a probe goes out through the ordinary client path.
 *
 * <h3>Why this check is the one that matters</h3>
 *
 * <p>The four controls the tool measures — the client query guard, the read deny list, the read scope and the
 * server-supplied caller parameters — are all on the bus endpoint a client's query arrives at. A probe that
 * reaches the data any other way passes none of them and still produces a number, which would be read as "the
 * caller can see N" when it means "a process with database access can see N". Nothing downstream would look
 * wrong.
 *
 * <p>So each case here is a way that happens, written as the failure rather than as the feature:
 *
 * <ul>
 *   <li>a local data source turns every probe into a direct database query — the only one of these that could
 *       arrive by accident, by adding a JDBC plugin to the build;</li>
 *   <li>a query provider that is not the remote one executes in process;</li>
 *   <li>a bus that is not a network bus delivers inside this JVM;</li>
 *   <li>a probe with no language is refused by the server as raw SQL, and one naming a {@code caller.*}
 *       parameter is refused as supplying a server value — both of which would be reported as "refused"
 *       beside a genuine scope refusal, saying two different things in one word.</li>
 * </ul>
 *
 * <p><b>Probed by deleting each guard.</b> Every case below was confirmed by removing the corresponding test
 * from {@code ClientPath} and watching this check fail, then restoring it — the clean run alone proves
 * nothing, because a guard that is never reached and a guard that is always satisfied look the same from here.
 *
 * @author Claude Code
 */
public class ClientPathCheck {

    /** A bus that is not a network bus: it would deliver to handlers in this JVM, of which there are none. */
    static final class InProcessBus implements Bus {
        @Override public Bus publish(String address, Object body, DeliveryOptions options) { return this; }
        @Override public Bus send(String address, Object body, DeliveryOptions options) { return this; }
        @Override public <T> Bus request(String address, Object body, DeliveryOptions options, Handler<AsyncResult<Message<T>>> replyHandler) { return this; }
        @Override public <T> Registration register(boolean local, String address, Handler<Message<T>> handler) { return () -> {}; }
        @Override public void close() {}
        @Override public boolean isOpen() { return true; }
        @Override public Bus setHook(BusHook hook) { return this; }
        @Override public dev.webfx.stack.com.bus.Registration addHook(BusHook hook) { return () -> {}; }
    }

    public static void main(String[] args) {
        Bus networkBus = new InProcessBus(); // stands in for a websocket bus; isNetworkBus decides, not the type
        Bus inProcessBus = new InProcessBus();
        QueryServiceProvider remote = new RemoteQueryServiceProvider();
        QueryServiceProvider local = new LocalQueryServiceProvider();

        section("A clean client path is accepted — without this, every refusal below proves nothing");
        check("remote provider, non-local data source, network bus: no refusal",
              ClientPath.refusal("MDS", networkBus, remote, id -> false, b -> true) == null);

        section("The ways a probe silently stops being a client-path probe");
        String localDataSource = ClientPath.refusal("MDS", networkBus, remote, id -> true, b -> true);
        check("a LOCAL data source is refused",
              localDataSource != null);
        check("and the refusal says the endpoint would never be entered",
              localDataSource != null && localDataSource.contains("never enter the client query endpoint"));
        check("locality is asked about THIS data source, not about data sources in general",
              ClientPath.refusal("MDS", networkBus, remote, "OTHER"::equals, b -> true) == null
              && ClientPath.refusal("MDS", networkBus, remote, "MDS"::equals, b -> true) != null);
        check("a null data source cannot be local, so it is not refused for that",
              ClientPath.refusal(null, networkBus, remote, id -> true, b -> true) == null);

        check("a non-remote query service provider is refused",
              ClientPath.refusal("MDS", networkBus, local, id -> false, b -> true) != null);
        check("no query service provider at all is refused",
              ClientPath.refusal("MDS", networkBus, null, id -> false, b -> true) != null);

        check("a bus that is not a network bus is refused",
              ClientPath.refusal("MDS", inProcessBus, remote, id -> false, b -> false) != null);
        check("no bus at all is refused",
              ClientPath.refusal("MDS", null, remote, id -> false, b -> true) != null);

        section("An interceptor must not be mistaken for the implementation");
        // After a boot, QueryService.getProvider() is DqlQueryInterceptorInitializer's lambda, not the remote
        // provider. Measured: the first boot of this tool refused itself on exactly that. So the question is
        // asked of the DECLARED provider, and a bare lambda is still not an answer to it.
        QueryServiceProvider interceptorLambda = argument -> null;
        check("a lambda standing in for an interceptor is NOT accepted as the implementation",
              ClientPath.refusal("MDS", networkBus, interceptorLambda, id -> false, b -> true) != null);
        check("the declared provider is read from the service loader, so an interceptor cannot hide it",
              ClientPath.declaredQueryServiceProvider() instanceof LocalOrRemoteQueryServiceProvider);

        section("The real wiring: the public overload asks the real questions");
        // The production lambda is 'bus instanceof WebSocketBus'. A WebSocketBus cannot be constructed from
        // here (package-private constructor, and constructing one would connect), so what is pinned is that
        // the real predicate REJECTS a bus that is not one. The remaining cell - that it accepts a real
        // WebSocketBus - is the instanceof itself.
        check("the public overload refuses a bus that is not a websocket bus",
              ClientPath.refusal("MDS", inProcessBus, remote) != null);
        check("the public overload refuses a provider that is not the remote one",
              ClientPath.refusal("MDS", inProcessBus, local) != null);

        section("The write door, asked the same way");
        // The provider class the real check names lives in a module this one does not depend on, so it
        // cannot be built here. The name is therefore injected, which is what makes the ACCEPTING branch
        // reachable at all -- a guard that refuses everything reads exactly like one that works, until
        // something is accepted. That the NAME is the right one is asserted where the provider is really
        // registered: SubmitPathCheck, in kbs-cli-application.
        dev.webfx.stack.db.submit.spi.SubmitServiceProvider submitProvider =
            new dev.webfx.stack.db.submit.spi.SubmitServiceProvider() {
                @Override public dev.webfx.platform.async.Future<dev.webfx.stack.db.submit.SubmitResult>
                    executeSubmit(dev.webfx.stack.db.submit.SubmitArgument argument) { return null; }
                @Override public dev.webfx.platform.async.Future<dev.webfx.platform.async.Batch<dev.webfx.stack.db.submit.SubmitResult>>
                    executeSubmitBatch(dev.webfx.platform.async.Batch<dev.webfx.stack.db.submit.SubmitArgument> batch) { return null; }
            };
        String itsOwnName = submitProvider.getClass().getName();
        check("a clean write path is accepted",
              ClientPath.submitRefusal("MDS", networkBus, submitProvider, itsOwnName, id -> false, b -> true)
              == null);
        check("a LOCAL data source is refused for a write too",
              ClientPath.submitRefusal("MDS", networkBus, submitProvider, itsOwnName, id -> true, b -> true)
              != null);
        check("and the refusal names the write endpoint, not the query one",
              ClientPath.submitRefusal("MDS", networkBus, submitProvider, itsOwnName, id -> true, b -> true)
                  .contains("client submit endpoint"));
        check("a provider that is not the expected one is refused",
              ClientPath.submitRefusal("MDS", networkBus, submitProvider, "no.such.Provider",
                                       id -> false, b -> true) != null);
        check("no submit provider at all is refused",
              ClientPath.submitRefusal("MDS", networkBus, null, itsOwnName, id -> false, b -> true) != null);
        check("a bus that is not a network bus is refused",
              ClientPath.submitRefusal("MDS", inProcessBus, submitProvider, itsOwnName, id -> false,
                                       b -> false) != null);
        check("no bus at all is refused",
              ClientPath.submitRefusal("MDS", null, submitProvider, itsOwnName, id -> false, b -> true)
              != null);
        check("the public overload asks the real questions, and refuses a bus that is not a websocket one",
              ClientPath.submitRefusal("MDS", inProcessBus, submitProvider) != null);

        section("'instanceof by name' is instanceof, which a plain equality is not");
        // The bug this pins: a plain equals() against the named class refused EVERY write, because what
        // the service loader registers is a subclass of it. Measured 2026-12-09.
        check("a class is itself", ClientPath.isOrExtends(String.class, "java.lang.String"));
        check("and it is its superclass", ClientPath.isOrExtends(Integer.class, "java.lang.Number"));
        check("and Object, which every chain ends at",
              ClientPath.isOrExtends(Integer.class, "java.lang.Object"));
        check("but not an unrelated class", !ClientPath.isOrExtends(String.class, "java.lang.Number"));
        check("nor a name nothing has", !ClientPath.isOrExtends(String.class, "no.such.Class"));

        section("A probe that the server would refuse for the tool's own reasons");
        QueryArgument noLanguage = QueryArgument.builder()
            .setDataSourceId("MDS").setStatement("select count(1) as n from Conversation").build();
        check("a statement with no language is refused before it is sent",
              ClientPath.refusalFor(noLanguage) != null);
        check("and the refusal explains it would be read as raw SQL",
              ClientPath.refusalFor(noLanguage).contains("raw SQL"));

        QueryArgument callerParameter = QueryArgument.builder()
            .setDataSourceId("MDS").setLanguage(DqlRunner.DQL)
            .setStatement("select count(1) as n from Conversation where viewerPerson=$1")
            .setParameters(6)
            .setParameterNames("caller.person")
            .build();
        check("a probe naming a server-supplied parameter is refused before it is sent",
              ClientPath.refusalFor(callerParameter) != null);

        QueryArgument ordinaryProbe = QueryArgument.builder()
            .setDataSourceId("MDS").setLanguage(DqlRunner.DQL)
            .setStatement("select count(1) as n from Conversation where event=$1")
            .setParameters(1857)
            .build();
        check("an ordinary DQL probe with positional parameters is accepted",
              ClientPath.refusalFor(ordinaryProbe) == null);
        check("a probe asking for a caller value in the STATEMENT is accepted — that is how it must be asked",
              ClientPath.refusalFor(QueryArgument.builder()
                  .setDataSourceId("MDS").setLanguage(DqlRunner.DQL)
                  .setStatement("select count(1) as n from Conversation where viewerPerson=CALLER_PERSON")
                  .build()) == null);
        check("no argument at all is refused",
              ClientPath.refusalFor(null) != null);

        // A DOTTED name, refused more strictly than the server requires. '?selectedEvent.name' is resolved
        // through a domain reader rather than from a bound value, so a value sent for one does not mean
        // what it looks like -- and this is the tool that measures read controls, so it holds itself to the
        // narrower rule. Added when the window began binding ?name parameters at all; before that no
        // argument from here carried a name of any kind.
        QueryArgument dottedName = QueryArgument.builder()
            .setDataSourceId("MDS").setLanguage(DqlRunner.DQL)
            .setStatement("select count(1) as n from Conversation where event=?selectedEvent.id")
            .setParameters(1857)
            .setParameterNames("selectedEvent.id")
            .build();
        check("a probe naming a dotted parameter is refused before it is sent",
              ClientPath.refusalFor(dottedName) != null);
        check("and the refusal names the parameter, so the operator can find it",
              ClientPath.refusalFor(dottedName).contains("selectedEvent.id"));
        check("a plain name is accepted, which is what makes ?name usable at all",
              ClientPath.refusalFor(QueryArgument.builder()
                  .setDataSourceId("MDS").setLanguage(DqlRunner.DQL)
                  .setStatement("select count(1) as n from Conversation where event=?event")
                  .setParameters(1857)
                  .setParameterNames("event")
                  .build()) == null);

        section("The runner builds arguments the path accepts");
        DqlRunner runner = new DqlRunner("MDS", 1000);
        QueryArgument built = runner.argumentFor("select count(1) as n from Conversation where event=$1", new Object[] {1857});
        check("the runner always sets the language",
              DqlRunner.DQL.equals(built.getLanguage()));
        check("the runner names nothing when nothing was named",
              built.getParameterNames() == null);
        // An empty array would claim a naming that is not there: the server reads "named" from the
        // presence of this array, not from its contents.
        check("nor when it is handed an empty array",
              runner.argumentFor("select 1 from Conversation", new Object[0], new String[0])
                  .getParameterNames() == null);
        QueryArgument named = runner.argumentFor(
            "select count(1) as n from Conversation where event=?event", new Object[] {1857},
            new String[] {"event"});
        check("and carries the names when the statement used them",
              named.getParameterNames() != null && named.getParameterNames().length == 1);
        check("in the same order as the values, which is the contract QueryArgument states",
              "event".equals(named.getParameterNames()[0]));

        // The server logs the statement it is handed. A comment is the one part of a statement written in
        // prose rather than in DQL, so it is where a member's name turns up - and the terminal used to hand
        // the text over exactly as typed, while the window blanked first. Same door now for both. Blanking,
        // not deletion: the length and the line breaks survive, so a position the server reports still
        // points at the right character.
        String noted = "-- why: chasing the booking for Alder\nselect id from Document where id=$1";
        QueryArgument withNote = runner.argumentFor(noted, new Object[] {1});
        check("a comment does not travel to the server's log",
              !withNote.getStatement().contains("Alder") && !withNote.getStatement().contains("why"));
        check("what is left still says what it asks",
              withNote.getStatement().contains("select id from Document where id=$1"));
        check("and keeps its line break, so a reported position still lands",
              withNote.getStatement().indexOf('\n') == noted.indexOf('\n')
              && withNote.getStatement().length() == noted.length());
        check("blanking twice changes nothing, so the window blanking first costs nothing",
              withNote.getStatement().equals(
                  runner.argumentFor(withNote.getStatement(), new Object[] {1}).getStatement()));
        check("a statement with no comment is handed over untouched",
              "select id from Document".equals(
                  runner.argumentFor("select id from Document", new Object[0]).getStatement()));
        check("a named argument the runner built still passes the floor",
              ClientPath.refusalFor(named) == null);
        check("the runner asks for column metadata, without which every column prints as col0",
              built.isSendMetadata());
        check("the runner declares it has no DQL runtime, so the server compiles expression fields",
              !built.isHasDqlRuntime());
        // It is a DEFAULT now rather than a constant, so the default itself is worth asserting: a tool
        // that silently started claiming a runtime it lacks would be sent terminals it cannot assemble.
        check("and that is what the plain constructor still chooses",
              !DqlRunner.DEFAULT_HAS_DQL_RUNTIME && !runner.hasDqlRuntime());
        DqlRunner claiming = new DqlRunner("MDS", 1000, true);
        check("a runner asked to claim one says so to the server",
              claiming.argumentFor("select id from Document", new Object[0], null).isHasDqlRuntime());
        // The window reads this back to build its table with. If it reported anything but what was
        // asked for, the table would compile the statement one way and the rows would have arrived the
        // other -- the 2026-12-11 mapping failure, re-armed by the flag becoming a choice.
        check("and reports the same thing to whoever builds a table from its rows",
              claiming.hasDqlRuntime());
        check("a claimed runtime still passes the argument floor",
              ClientPath.refusalFor(claiming.argumentFor("select id from Document",
                  new Object[0], null)) == null);
        check("so what the runner builds passes the argument check",
              ClientPath.refusalFor(built) == null);
        section("The write runner builds arguments the write door accepts");
        DqlSubmitRunner writer = new DqlSubmitRunner("MDS", 1000);
        dev.webfx.stack.db.submit.SubmitArgument write =
            writer.argumentFor("update Document set confirmed=true where id in (1)", new Object[0]);
        check("it declares DQL, without which the server reads it as raw SQL",
              DqlSubmitRunner.DQL.equals(write.getLanguage()));
        check("and the floor it checks itself against passes what it builds",
              DqlSubmitRunner.refusalFor(write) == null);
        check("it never asks for generated keys it has nothing to do with", !write.returnGeneratedKeys());
        // A write intent is a claim a caller makes about its own write. An instrument that declared one
        // would be measuring the narrowed path rather than the one an ordinary client takes.
        check("and it declares no write intent", write.getWriteIntent() == null);
        check("null parameters become an empty array rather than travelling as null",
              writer.argumentFor("delete Document where id in (1)", null).getParameters() != null);
        check("a statement with no language is refused before it is sent",
              DqlSubmitRunner.refusalFor(dev.webfx.stack.db.submit.SubmitArgument.builder()
                  .setDataSourceId("MDS").setStatement("delete Document where id in (1)").build()) != null);
        check("nothing at all is refused", DqlSubmitRunner.refusalFor(null) != null);
        check("a blank statement is refused",
              DqlSubmitRunner.refusalFor(writer.argumentFor("  ", new Object[0])) != null);
        // The read path's reason, and it weighs more here: a write is the statement an operator is likeliest
        // to have written a note above, explaining who asked for it.
        check("a comment on a WRITE does not travel either",
              !writer.argumentFor("update Document set confirmed=true where id in (1) -- Alder rang",
                                  new Object[0]).getStatement().contains("Alder"));
        check("and a write that is nothing but a comment is refused as such",
              DqlSubmitRunner.refusalFor(writer.argumentFor("-- just thinking", new Object[0])) != null);
        // SubmitArgument carries no parameter names -- QueryArgument does and this one does not -- so a
        // write written with :name cannot bind anything. Said here rather than at the far end, where it
        // arrives as a bind-count mismatch.
        check("a write using named values is refused, by name",
              DqlSubmitRunner.refusalForStatement("update Document set confirmed=true where event=:ev", true)
                  != null);
        check("and the refusal says what to write instead",
              DqlSubmitRunner.refusalForStatement("update Document set confirmed=true where event=:ev", true)
                  .contains("$1, $2"));
        check("a write using positional values is not refused",
              DqlSubmitRunner.refusalForStatement("update Document set confirmed=true where event=$1", false)
                  == null);
        check("a block of nothing but a comment is refused",
              DqlSubmitRunner.refusalForStatement("// just thinking", false) != null);
        check("an empty transaction is refused rather than sent",
              refusesEmptyBatch(writer));


        System.exit(report("ClientPathCheck"));
    }

    private static boolean refusesEmptyBatch(DqlSubmitRunner writer) {
        try {
            writer.runBatch(java.util.List.of());
            return false;
        } catch (IllegalArgumentException refused) {
            return true;
        }
    }
}
