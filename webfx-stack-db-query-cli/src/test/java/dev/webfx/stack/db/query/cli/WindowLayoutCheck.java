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
        layout.save(false, 0.45, WindowLayout.DEFAULT_EDITOR_HEIGHT, WindowLayout.DEFAULT_CLASSES_HEIGHT);
        check("the directory was created", Files.isDirectory(conf));
        check("folded away", !layout.browserShowing());
        check("and the width it had", layout.browserWidth() == 0.45);
        layout.save(true, 0.45, WindowLayout.DEFAULT_EDITOR_HEIGHT, WindowLayout.DEFAULT_CLASSES_HEIGHT);
        check("opening again is remembered too", layout.browserShowing());

        section("Which reading a new answer opens with");
        // Remembered for the same reason the statement toggle is: somebody comparing what the server
        // sent against what a client draws is asking that of a session's worth of statements, not one.
        check("a window nobody has set opens drawn, not raw", !layout.rawReading());
        layout.saveRawReading(true);
        check("and what was chosen comes back", layout.rawReading());
        check("read again from the file rather than from memory",
            new WindowLayout(conf).rawReading());
        layout.saveRawReading(false);
        check("including choosing it back", !layout.rawReading());

        section("Whether statements claim a DQL runtime");
        check("a window nobody has set claims none, which is the truth about this tool",
            !layout.dqlRuntime() && !WindowLayout.DEFAULT_DQL_RUNTIME);
        layout.saveDqlRuntime(true);
        check("a claim made is remembered", layout.dqlRuntime());
        check("including by a window opened fresh", new WindowLayout(conf).dqlRuntime());
        layout.saveDqlRuntime(false);
        check("and giving it up is remembered too", !layout.dqlRuntime());
        check("the two readings are kept apart: choosing one did not move the other",
            !layout.rawReading());

        section("Whether the class list is narrowed to the caller's reach");
        check("a window nobody has set shows every class",
            !layout.onlyReadable() && !WindowLayout.DEFAULT_ONLY_READABLE);
        layout.saveOnlyReadable(true);
        check("narrowing it is remembered", layout.onlyReadable());
        check("including by a window opened fresh", new WindowLayout(conf).onlyReadable());
        layout.saveOnlyReadable(false);
        check("and widening it again is too", !layout.onlyReadable());

        section("The width is kept even while it is hidden");
        // Remembering only "it was closed" would reopen at the default third: somebody who had narrowed
        // it to a sliver would get back a third of their screen, which is worse than not remembering.
        layout.save(false, 0.12, WindowLayout.DEFAULT_EDITOR_HEIGHT, WindowLayout.DEFAULT_CLASSES_HEIGHT);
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

        section("The editor's share of the height comes back too");
        check("a window nobody dragged gets the default",
              new WindowLayout(Files.createTempDirectory("kbs-fresh").resolve("conf")).editorHeight()
              == WindowLayout.DEFAULT_EDITOR_HEIGHT);
        layout.save(true, 0.3, 0.55, WindowLayout.DEFAULT_CLASSES_HEIGHT);
        check("a dragged bar is remembered", layout.editorHeight() == 0.55);
        check("and it is kept independently of the browser", layout.browserWidth() == 0.3);

        section("Neither half of the window can be lost to a broken file");
        // Tighter than the browser's clamp on purpose: a folded browser has a button to bring it back,
        // and a vanished editor or results pane has nothing but an invisible divider.
        Files.writeString(layout.file(), "editorHeight=0.99\n");
        check("an editor that would swallow the results is clamped", layout.editorHeight() == 0.85);
        Files.writeString(layout.file(), "editorHeight=0.0\n");
        check("an editor dragged to nothing is clamped", layout.editorHeight() == 0.1);
        Files.writeString(layout.file(), "editorHeight=-2\n");
        check("and so is a negative one", layout.editorHeight() == 0.1);
        Files.writeString(layout.file(), "editorHeight=sideways\n");
        check("nonsense falls back to the default", layout.editorHeight() == WindowLayout.DEFAULT_EDITOR_HEIGHT);
        Files.writeString(layout.file(), "browserWidth=0.4\n");
        check("a file with no editor height at all falls back too",
              layout.editorHeight() == WindowLayout.DEFAULT_EDITOR_HEIGHT);

        section("The class list's share of the browser comes back too");
        check("a window nobody dragged gets the default",
              new WindowLayout(Files.createTempDirectory("kbs-fresh2").resolve("conf")).classesHeight()
              == WindowLayout.DEFAULT_CLASSES_HEIGHT);
        Files.writeString(layout.file(), "classesHeight=0.99\n");
        check("a list that would swallow the fields is clamped", layout.classesHeight() == 0.85);
        Files.writeString(layout.file(), "classesHeight=0\n");
        check("and one dragged to nothing is clamped", layout.classesHeight() == 0.1);
        Files.writeString(layout.file(), "classesHeight=sideways\n");
        check("nonsense falls back", layout.classesHeight() == WindowLayout.DEFAULT_CLASSES_HEIGHT);

        section("The four facts do not get crossed");
        // FOUR DISTINCT VALUES on purpose. save() takes three doubles in a row, so transposing two of
        // them is a one-character slip that would open somebody's window with the editor's fraction as
        // the browser's width -- and with equal values in the fixtures, every assertion would still pass.
        layout.save(false, 0.21, 0.32, 0.43);
        check("the browser width is the browser width", layout.browserWidth() == 0.21);
        check("the editor height is the editor height", layout.editorHeight() == 0.32);
        check("the class list height is its own", layout.classesHeight() == 0.43);
        check("and the flag is not one of the numbers", !layout.browserShowing());

        section("The theme and the open panel, which are written at their own moments");
        WindowLayout fresh = new WindowLayout(Files.createTempDirectory("kbs-theme").resolve("conf"));
        check("a window nobody has themed is light", !fresh.darkMode());
        check("and opens on the default panel", fresh.panel().equals(WindowLayout.DEFAULT_PANEL));

        // THE POINT OF THESE CASES. saveDarkMode and savePanel are separate writers from save(), so the
        // way they could go wrong is by writing their one key over a file and losing the other five.
        layout.save(true, 0.21, 0.32, 0.43);
        layout.saveDarkMode(true);
        check("the theme is remembered", layout.darkMode());
        check("and the geometry survived a theme write",
              layout.browserWidth() == 0.21 && layout.editorHeight() == 0.32
              && layout.classesHeight() == 0.43 && layout.browserShowing());
        layout.savePanel("settings");
        check("the panel is remembered", layout.panel().equals("settings"));
        check("and the geometry survived that too",
              layout.browserWidth() == 0.21 && layout.editorHeight() == 0.32
              && layout.classesHeight() == 0.43);
        check("as did the theme", layout.darkMode());
        layout.save(false, 0.5, 0.5, 0.5);
        check("while a geometry write leaves the theme alone", layout.darkMode());
        check("and the open panel alone", layout.panel().equals("settings"));

        section("A panel name that means nothing falls back rather than opening nothing");
        Files.writeString(layout.file(), "panel=\n");
        check("blank falls back", layout.panel().equals(WindowLayout.DEFAULT_PANEL));
        Files.writeString(layout.file(), "panel=   domain   \n");
        check("and is trimmed", layout.panel().equals("domain"));
        Files.writeString(layout.file(), "darkMode=yes please\n");
        check("a darkMode that is not a boolean reads as light", !layout.darkMode());

        section("The two numbers the operator sets, clamped so a typo cannot wedge the window");
        WindowLayout prefs = new WindowLayout(Files.createTempDirectory("kbs-prefs").resolve("conf"));
        check("font size defaults", prefs.editorFontSize() == WindowLayout.DEFAULT_EDITOR_FONT_SIZE);
        check("timeout defaults", prefs.statementTimeoutSeconds() == WindowLayout.DEFAULT_TIMEOUT_SECONDS);
        prefs.saveEditorFontSize(17);
        prefs.saveStatementTimeoutSeconds(90);
        check("a chosen font size comes back", prefs.editorFontSize() == 17);
        check("a chosen timeout comes back", prefs.statementTimeoutSeconds() == 90);
        // Clamped on the way IN as well as out, so a file written by this tool is already in range.
        prefs.saveEditorFontSize(400);
        check("an absurd font size is clamped when written",
              prefs.editorFontSize() == WindowLayout.MAX_EDITOR_FONT_SIZE);
        prefs.saveStatementTimeoutSeconds(0);
        check("a zero timeout is clamped when written",
              prefs.statementTimeoutSeconds() == WindowLayout.MIN_TIMEOUT_SECONDS);
        Files.writeString(prefs.file(), "editorFontSize=2\nstatementTimeoutSeconds=99999\n");
        check("and a hand-edited file is clamped when read",
              prefs.editorFontSize() == WindowLayout.MIN_EDITOR_FONT_SIZE
              && prefs.statementTimeoutSeconds() == WindowLayout.MAX_TIMEOUT_SECONDS);
        Files.writeString(prefs.file(), "editorFontSize=big\nstatementTimeoutSeconds=\n");
        check("nonsense falls back to the defaults",
              prefs.editorFontSize() == WindowLayout.DEFAULT_EDITOR_FONT_SIZE
              && prefs.statementTimeoutSeconds() == WindowLayout.DEFAULT_TIMEOUT_SECONDS);

        section("The remembered facts still do not get crossed");
        layout.save(true, 0.21, 0.32, 0.43);
        layout.saveDarkMode(true);
        layout.savePanel("settings");
        layout.saveEditorFontSize(17);
        layout.saveStatementTimeoutSeconds(90);
        layout.saveShowStatement(false);
        check("every one of them is itself",
              layout.browserWidth() == 0.21 && layout.editorHeight() == 0.32
              && layout.classesHeight() == 0.43 && layout.darkMode()
              && layout.panel().equals("settings") && layout.editorFontSize() == 17
              && layout.statementTimeoutSeconds() == 90 && !layout.showStatement());
        // Set to FALSE above on purpose: the default is true, so a getter that ignored the file would
        // pass a test written the other way round and nobody would know it was reading a constant.
        layout.saveShowStatement(true);
        check("and it comes back when it is set back", layout.showStatement());
        check("with nothing written it is the default",
              new WindowLayout(Files.createTempDirectory("window-layout-fresh")).showStatement()
              == WindowLayout.DEFAULT_SHOW_STATEMENT);

        section("The two things a repeat can be told to do differently");
        // Both default to OFF, so each is set to TRUE here: a getter that ignored the file and answered
        // with the constant would pass a check written the other way round, and the file would be
        // write-only with nobody the wiser. The same trap showStatement is checked against, inverted
        // because the default is.
        WindowLayout rerun = new WindowLayout(Files.createTempDirectory("window-layout-rerun"));
        check("a fresh file repeats onto the same tab",
              !rerun.rerunOpensNewTab() && !WindowLayout.DEFAULT_RERUN_NEW_TAB);
        check("and repeats as the caller that produced it",
              !rerun.rerunUsesCurrentSession() && !WindowLayout.DEFAULT_RERUN_CURRENT_SESSION);
        rerun.saveRerunOpensNewTab(true);
        rerun.saveRerunUsesCurrentSession(true);
        check("both come back when they are set", rerun.rerunOpensNewTab()
                                                  && rerun.rerunUsesCurrentSession());
        rerun.saveRerunOpensNewTab(false);
        check("and they are two facts, not one",
              !rerun.rerunOpensNewTab() && rerun.rerunUsesCurrentSession());

        section("It holds nothing that needs protecting");
        layout.save(true, 0.3, 0.4, 0.6);
        String contents = Files.readString(layout.file());
        check("a boolean and three numbers, and nothing else",
              contents.contains("browserShowing") && contents.contains("browserWidth")
              && contents.contains("editorHeight") && contents.contains("classesHeight")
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
