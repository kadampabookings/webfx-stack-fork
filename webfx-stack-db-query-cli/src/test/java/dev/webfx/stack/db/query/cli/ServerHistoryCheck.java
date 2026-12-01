package dev.webfx.stack.db.query.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * That the servers offered in the window's header are the ones that worked, newest first.
 *
 * <p>Small, and checked anyway because its failure is silent: {@code remember} swallows its errors on
 * purpose — not being able to write down a hostname must never fail a run — so a list that never saves
 * anything looks exactly like a list nobody has added to yet. That is how the first version shipped
 * offering one entry where two were expected.
 *
 * @author Claude Code
 */
public final class ServerHistoryCheck {

    private static int pass, fail;

    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("kbs-server-history");
        Path conf = directory.resolve("conf");
        ServerHistory history = new ServerHistory(conf);

        section("Nothing yet");
        check("an absent file is an empty list, not a failure", history.load().isEmpty());

        section("Remembering, into a conf/ that does not exist yet");
        history.remember("wss://staging.kadampabookings.org");
        check("the directory was created", Files.isDirectory(conf));
        check("and the file written", Files.exists(history.file()));
        check("one entry", history.load().size() == 1);
        check("stored canonically, with its port",
              "wss://staging.kadampabookings.org:443".equals(history.load().get(0)));

        section("Newest first, and no duplicates");
        history.remember("http://localhost:8080");
        check("two now", history.load().size() == 2);
        check("the newest is first", history.load().get(0).contains("localhost"));
        // Stored as the BUS form, which is the point of canonicalising: somebody who types the http
        // origin and somebody who types the ws one have named the same server, and the list says so
        // instead of offering both.
        check("an http:// origin is remembered as its ws:// equivalent",
              "ws://localhost:8080".equals(history.load().get(0)));
        history.remember("wss://staging.kadampabookings.org:443");
        check("re-using one does not add a second copy", history.load().size() == 2);
        check("it moves to the front instead",
              history.load().get(0).startsWith("wss://staging"));

        section("The same server written two ways is one server");
        history.remember("wss://staging.kadampabookings.org");
        check("with and without the default port are not two entries", history.load().size() == 2);

        section("Only what can be parsed");
        history.remember("not a url");
        check("nonsense is not remembered", history.load().size() == 2);
        history.remember(null);
        check("nor is nothing", history.load().size() == 2);

        section("A cap, so the list stays worth clicking");
        for (int i = 0; i < 12; i++)
            history.remember("wss://host" + i + ".example.org");
        List<String> capped = history.load();
        check("never more than eight", capped.size() == 8);
        check("and it kept the newest", capped.get(0).contains("host11"));

        section("A corrupt line is skipped, not fatal");
        Files.writeString(history.file(), "wss://good.example.org:443\nnot a url\n\n");
        check("the good one is read", history.load().size() == 1);
        check("and it is the good one", history.load().get(0).contains("good.example.org"));

        System.out.println();
        System.out.println("ServerHistoryCheck: " + pass + " passed, " + fail + " failed");
        System.exit(fail == 0 ? 0 : 1);
    }

    private static void section(String title) {
        System.out.println();
        System.out.println(title);
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (ok) pass++; else fail++;
    }
}
