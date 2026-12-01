package dev.webfx.stack.db.query.cli;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * That a remembered window arrangement comes back, and that a broken one cannot trap anybody.
 *
 * <p>The assertions that matter are the clamping ones. A layout file is the kind of thing that gets
 * hand-edited or truncated, and a width of 0.999 or -3 would open a window whose browser fills the
 * screen or is a pixel wide, leaving somebody dragging to recover from a preference they never set.
 *
 * @author Claude Code
 */
public final class WindowLayoutCheck {

    private static int pass, fail;

    public static void main(String[] args) throws Exception {
        Path conf = Files.createTempDirectory("kbs-window-layout").resolve("conf");
        WindowLayout layout = new WindowLayout(conf);

        section("A window nobody has arranged");
        check("the browser shows", layout.browserShowing());
        check("at a third of the width", layout.browserWidth() == WindowLayout.DEFAULT_WIDTH);
        check("and no file was created by asking", !Files.exists(layout.file()));

        section("What was arranged comes back");
        layout.save(false, 0.45);
        check("the directory was created", Files.isDirectory(conf));
        check("folded away", !layout.browserShowing());
        check("and the width it had", layout.browserWidth() == 0.45);
        layout.save(true, 0.45);
        check("opening again is remembered too", layout.browserShowing());

        section("The width is kept even while it is hidden");
        // Remembering only "it was closed" would reopen at the default third: somebody who had narrowed
        // it to a sliver would get back a third of their screen, which is worse than not remembering.
        layout.save(false, 0.12);
        check("still 0.12 while folded", layout.browserWidth() == 0.12);

        section("A broken file cannot trap anybody");
        Files.writeString(layout.file(), "browserShowing=true\nbrowserWidth=0.999\n");
        check("too wide is clamped", layout.browserWidth() == 0.9);
        Files.writeString(layout.file(), "browserShowing=true\nbrowserWidth=-3\n");
        check("negative is clamped", layout.browserWidth() == 0.05);
        Files.writeString(layout.file(), "browserShowing=true\nbrowserWidth=sideways\n");
        check("nonsense falls back to the default", layout.browserWidth() == WindowLayout.DEFAULT_WIDTH);
        Files.writeString(layout.file(), "browserWidth=0.4\n");
        check("a missing flag falls back too", layout.browserShowing() == WindowLayout.DEFAULT_SHOWING);
        check("while the width it does have is kept", layout.browserWidth() == 0.4);
        Files.writeString(layout.file(), "this is not a properties file at all\u0000");
        check("and an unreadable one is simply no layout",
              layout.browserShowing() == WindowLayout.DEFAULT_SHOWING);

        section("It holds nothing that needs protecting");
        layout.save(true, 0.3);
        String contents = Files.readString(layout.file());
        check("a boolean and a number, and nothing else",
              contents.contains("browserShowing") && contents.contains("browserWidth")
              && !contents.contains("select") && !contents.contains("wss://"));

        System.out.println();
        System.out.println("WindowLayoutCheck: " + pass + " passed, " + fail + " failed");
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
