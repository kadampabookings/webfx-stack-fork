package dev.webfx.stack.db.query.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * How the window was arranged last time: which panel was open and how wide, where each of the two bars
 * inside it was left, whether it was dark, and the two numbers the operator can set for themselves.
 *
 * <h3>Not a secret, and said so</h3>
 *
 * <p>This holds two booleans, three fractions and a tool's name. No statement, no hostname, no session — so unlike the pad of
 * statements beside it in {@code conf/} it is a plain readable file with no deny rule and no guard
 * pattern. A file in {@code conf/} looks sensitive by association, and the next person to add one should
 * be able to see which kind this is without opening it.
 *
 * <h3>Both facts or neither</h3>
 *
 * <p>Remembering only "it was closed" would reopen the browser at the default third of the window, which
 * is a worse offer than not remembering at all: somebody who had narrowed it to a sliver gets it back as
 * a third of their screen. The width is the companion fact, and is kept even while the browser is hidden
 * so that showing it again restores the arrangement rather than a default.
 *
 * @author Claude Code
 */
public final class WindowLayout {

    public static final String FILE_NAME = "kbs-cli-window.properties";

    private static final String BROWSER_SHOWING = "browserShowing";
    private static final String BROWSER_WIDTH = "browserWidth";
    private static final String EDITOR_HEIGHT = "editorHeight";
    private static final String CLASSES_HEIGHT = "classesHeight";
    private static final String DARK_MODE = "darkMode";
    private static final String PANEL = "panel";
    private static final String SHOW_STATEMENT = "showStatement";
    private static final String RAW_READING = "rawReading";
    private static final String EXPLORER_TREE = "explorerTree";
    private static final String DQL_RUNTIME = "dqlRuntime";
    private static final String ONLY_READABLE = "onlyReadable";
    private static final String HISTORY_SHOWS_WRITES = "statementHistoryShowsWrites";
    private static final String RERUN_NEW_TAB = "rerunOpensNewTab";
    private static final String RERUN_CURRENT_SESSION = "rerunUsesCurrentSession";
    private static final String EDITOR_FONT_SIZE = "editorFontSize";
    private static final String TIMEOUT_SECONDS = "statementTimeoutSeconds";
    private static final String HISTORY_LIMIT = "statementHistoryLimit";

    /** What a window that has never been arranged gets: the browser open, at a third of the width. */
    public static final boolean DEFAULT_SHOWING = true;
    public static final double DEFAULT_WIDTH = 0.3;

    /**
     * The share of the height the editor starts with — about what it occupied when it was a fixed four
     * rows in a 700px window, so a window nobody has dragged opens looking as it did before the bar.
     */
    public static final double DEFAULT_EDITOR_HEIGHT = 0.27;

    /**
     * The share of the browser's height the class list starts with — half, which is what the list and the
     * field table shared when they simply grew together.
     */
    public static final double DEFAULT_CLASSES_HEIGHT = 0.5;

    /** Light, because that is what every window of this tool has looked like until now. */
    public static final boolean DEFAULT_DARK = false;

    /** The panel the left bar opens on, by the tool's own name. */
    public static final String DEFAULT_PANEL = "domain";

    /**
     * Whether a result shows the statement that produced it. On, because the question it answers —
     * "what did I ask to get this?" — has no other reliable answer once the editor has moved on.
     */
    public static final boolean DEFAULT_SHOW_STATEMENT = true;

    /**
     * Whether a new answer opens as the raw reading rather than the table a client draws. Off: the
     * drawn reading is what a client of this server would show, and that is the ordinary question. The
     * raw one answers "what did the server actually send", which is a question you go looking for —
     * and, once you are looking, you are usually asking it of more than one statement, which is why it
     * is remembered at all.
     */
    public static final boolean DEFAULT_RAW_READING = false;

    /**
     * A new answer opens as a grid.
     *
     * <p>The grid is the shape an answer arrives in, and the one that survives having no entities
     * behind it. The tree is a question asked ABOUT an answer, so it is opened rather than defaulted
     * to -- but once opened it stays, because somebody exploring a graph is not doing it once.
     */
    public static final boolean DEFAULT_EXPLORER_TREE = false;

    /**
     * Whether a statement claims a DQL runtime. Off, because this tool has none — see
     * {@link DqlRunner#DEFAULT_HAS_DQL_RUNTIME}, which is the truth this default states.
     *
     * <p>Remembered even though it changes what the SERVER does, which is more than the other
     * preferences here claim. The case for remembering it is the case for having it: asking the same
     * statement both ways is a session's work, not a click. The case against is that a mode nobody
     * remembers choosing would quietly change every later answer — met not by forgetting it but by
     * saying so on each result it produces.
     */
    public static final boolean DEFAULT_DQL_RUNTIME = false;

    /**
     * Whether the class list is narrowed to what the chosen caller is declared to read. Off, because the
     * list's own job is to show all 109 and say which is which: a window that opened already filtered
     * would be hiding most of its subject from somebody who did not ask it to.
     *
     * <p>Remembered all the same, because somebody who DID ask is working through one caller's reach and
     * will ask again for the next statement.
     */
    public static final boolean DEFAULT_ONLY_READABLE = false;

    /**
     * Whether the History panel is showing writes rather than reads. READS, because the two lists are
     * not equally dangerous: every row carries a button that repeats it with the values it was run
     * with, and for an update or a delete that is a second execution one click away. Two exclusive
     * modes rather than a "show everything" tick, so that whatever is on screen is all of one kind and
     * a mis-click can be the wrong row but never the wrong KIND of row.
     */
    public static final boolean DEFAULT_HISTORY_SHOWS_WRITES = false;

    /**
     * Whether a repeat lands beside the result it repeats rather than on top of it. Off, because the
     * ordinary reason to repeat is that the answer may have moved on, and that is one answer, not two —
     * and a result worth keeping beside its repeat can be pinned, which already says so.
     */
    public static final boolean DEFAULT_RERUN_NEW_TAB = false;

    /**
     * Whether a repeat asks as whoever is selected now rather than as the caller that produced it. Off,
     * because "rerun" means repeat: the values and the session are as much the question as the statement
     * is, and a repeat that silently changed either would be a new question wearing the old one's label.
     *
     * <p>On, it becomes the other useful thing — the same question put to somebody else, which is the
     * comparison this whole window is for. Both are wanted; only one can be the default, and the one
     * that cannot surprise anybody wins.
     */
    public static final boolean DEFAULT_RERUN_CURRENT_SESSION = false;

    /** The editor's point size, and the range a window stays usable in. */
    public static final int DEFAULT_EDITOR_FONT_SIZE = 13, MIN_EDITOR_FONT_SIZE = 9, MAX_EDITOR_FONT_SIZE = 24;

    /**
     * How long a statement may take, in seconds.
     *
     * <p>The floor is five rather than one: a read that is refused because the operator typed 1 looks
     * exactly like a read the server refused, and this tool exists to tell those apart. The ceiling is
     * five minutes, which is longer than anything this window should be asking a production server for
     * and short enough that a mistyped value cannot wedge it until somebody kills the process.
     */
    public static final int DEFAULT_TIMEOUT_SECONDS = 30, MIN_TIMEOUT_SECONDS = 5, MAX_TIMEOUT_SECONDS = 300;

    /**
     * How many executed statements the history keeps.
     *
     * <p>The floor is not zero: a limit of zero would be a Clear that happens by itself and cannot be
     * undone, which is a different feature wearing this one's name.
     */
    public static final int DEFAULT_HISTORY_LIMIT = 100, MIN_HISTORY_LIMIT = 10, MAX_HISTORY_LIMIT = 1000;

    private final Path file;

    public WindowLayout(Path confDirectory) {
        this.file = confDirectory.resolve(FILE_NAME);
    }

    public Path file() {
        return file;
    }

    /** Whether the model browser was showing, or the default when nothing was remembered. */
    public boolean browserShowing() {
        String value = read().getProperty(BROWSER_SHOWING);
        return value == null ? DEFAULT_SHOWING : Boolean.parseBoolean(value);
    }

    /**
     * The divider position the browser had, clamped to something usable.
     *
     * <p>Clamped rather than trusted: a hand-edited or truncated file should not be able to open a
     * window whose browser is a pixel wide or fills the screen, leaving somebody dragging to recover.
     */
    public double browserWidth() {
        try {
            double width = Double.parseDouble(read().getProperty(BROWSER_WIDTH, ""));
            if (Double.isNaN(width))
                return DEFAULT_WIDTH;
            return Math.min(0.9, Math.max(0.05, width));
        } catch (NumberFormatException | NullPointerException e) {
            return DEFAULT_WIDTH;
        }
    }

    /**
     * The share of the height the statement editor had, clamped so neither half can be lost.
     *
     * <p>The clamp is tighter than the browser's on purpose. A browser folded to a sliver can be
     * reopened from its own button; an editor dragged to nothing has no such handle, and neither has a
     * results pane — whichever vanished, the only way back is to find a divider you cannot see.
     */
    public double editorHeight() {
        return fraction(EDITOR_HEIGHT, DEFAULT_EDITOR_HEIGHT);
    }

    /** One stored fraction, clamped to 0.1–0.85 so neither half of a bar can be lost to a broken file. */
    private double fraction(String key, double fallback) {
        try {
            double value = Double.parseDouble(read().getProperty(key, ""));
            if (Double.isNaN(value))
                return fallback;
            return Math.min(0.85, Math.max(0.1, value));
        } catch (NumberFormatException | NullPointerException e) {
            return fallback;
        }
    }

    /** The share of the browser's height the class list had, clamped like the editor's and for the same reason. */
    public double classesHeight() {
        return fraction(CLASSES_HEIGHT, DEFAULT_CLASSES_HEIGHT);
    }

    /** The editor's point size, clamped to something readable. */
    public int editorFontSize() {
        return whole(EDITOR_FONT_SIZE, DEFAULT_EDITOR_FONT_SIZE, MIN_EDITOR_FONT_SIZE, MAX_EDITOR_FONT_SIZE);
    }

    /** How long a statement may take, in seconds. */
    public int statementTimeoutSeconds() {
        return whole(TIMEOUT_SECONDS, DEFAULT_TIMEOUT_SECONDS, MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS);
    }

    /** How many executed statements the history keeps. */
    public int statementHistoryLimit() {
        return whole(HISTORY_LIMIT, DEFAULT_HISTORY_LIMIT, MIN_HISTORY_LIMIT, MAX_HISTORY_LIMIT);
    }

    /** Writes the editor's point size. Its own moment, like the theme's. */
    public void saveEditorFontSize(int points) {
        put(EDITOR_FONT_SIZE, String.valueOf(
            Math.min(MAX_EDITOR_FONT_SIZE, Math.max(MIN_EDITOR_FONT_SIZE, points))));
    }

    /** Writes the statement timeout, in seconds. */
    public void saveStatementTimeoutSeconds(int seconds) {
        put(TIMEOUT_SECONDS, String.valueOf(
            Math.min(MAX_TIMEOUT_SECONDS, Math.max(MIN_TIMEOUT_SECONDS, seconds))));
    }

    /** Writes how many executed statements the history keeps. */
    public void saveStatementHistoryLimit(int entries) {
        put(HISTORY_LIMIT, String.valueOf(
            Math.min(MAX_HISTORY_LIMIT, Math.max(MIN_HISTORY_LIMIT, entries))));
    }

    /** One stored whole number, clamped — the same contract {@link #fraction} has for the bars. */
    private int whole(String key, int fallback, int min, int max) {
        try {
            int value = Integer.parseInt(read().getProperty(key, "").trim());
            return Math.min(max, Math.max(min, value));
        } catch (NumberFormatException | NullPointerException e) {
            return fallback;
        }
    }

    /** Whether the window was dark. */
    public boolean darkMode() {
        String value = read().getProperty(DARK_MODE);
        return value == null ? DEFAULT_DARK : Boolean.parseBoolean(value);
    }

    /** Whether each result shows the statement that produced it. */
    public boolean showStatement() {
        String value = read().getProperty(SHOW_STATEMENT);
        return value == null ? DEFAULT_SHOW_STATEMENT : Boolean.parseBoolean(value);
    }

    /** Whether a new answer opens as the raw reading. */
    public boolean rawReading() {
        String value = read().getProperty(RAW_READING);
        return value == null ? DEFAULT_RAW_READING : Boolean.parseBoolean(value);
    }

    /** Whether a new answer opens as the tree, where it has entities to put in one. */
    public boolean explorerTree() {
        String value = read().getProperty(EXPLORER_TREE);
        return value == null ? DEFAULT_EXPLORER_TREE : Boolean.parseBoolean(value);
    }

    /** Whether a statement claims a DQL runtime. */
    public boolean dqlRuntime() {
        String value = read().getProperty(DQL_RUNTIME);
        return value == null ? DEFAULT_DQL_RUNTIME : Boolean.parseBoolean(value);
    }

    /** Whether the class list shows only what the caller is declared to read. */
    public boolean onlyReadable() {
        String value = read().getProperty(ONLY_READABLE);
        return value == null ? DEFAULT_ONLY_READABLE : Boolean.parseBoolean(value);
    }

    /** Whether the History panel is showing writes rather than reads. */
    public boolean statementHistoryShowsWrites() {
        String value = read().getProperty(HISTORY_SHOWS_WRITES);
        return value == null ? DEFAULT_HISTORY_SHOWS_WRITES : Boolean.parseBoolean(value);
    }

    /** Whether a repeat opens a tab of its own. */
    public boolean rerunOpensNewTab() {
        String value = read().getProperty(RERUN_NEW_TAB);
        return value == null ? DEFAULT_RERUN_NEW_TAB : Boolean.parseBoolean(value);
    }

    /** Whether a repeat asks as the caller selected now, rather than as the one that produced it. */
    public boolean rerunUsesCurrentSession() {
        String value = read().getProperty(RERUN_CURRENT_SESSION);
        return value == null ? DEFAULT_RERUN_CURRENT_SESSION : Boolean.parseBoolean(value);
    }

    /** Which tool the panel was showing, or the default when the remembered one means nothing any more. */
    public String panel() {
        String value = read().getProperty(PANEL);
        return value == null || value.isBlank() ? DEFAULT_PANEL : value.trim();
    }

    /**
     * Writes the theme on its own.
     *
     * <p>A separate writer from {@link #save}, deliberately, and not a contradiction of the note there.
     * That one exists because the four geometry facts are written at the same two moments and a second
     * writer would be a second chance to write one and forget the rest. The theme is not one of those
     * moments: it changes when somebody ticks a box, long before the window closes, and folding it into
     * the geometry writer would mean reading three dividers to record a checkbox.
     */
    public void saveDarkMode(boolean dark) {
        put(DARK_MODE, String.valueOf(dark));
    }

    /** Writes whether results show their statement. */
    public void saveShowStatement(boolean showing) {
        put(SHOW_STATEMENT, String.valueOf(showing));
    }

    /** Writes which reading a new answer opens with. */
    public void saveRawReading(boolean raw) {
        put(RAW_READING, String.valueOf(raw));
    }

    /** Writes whether a new answer opens as the tree. */
    public void saveExplorerTree(boolean tree) {
        put(EXPLORER_TREE, String.valueOf(tree));
    }

    /** Writes whether statements claim a DQL runtime. */
    public void saveDqlRuntime(boolean runtime) {
        put(DQL_RUNTIME, String.valueOf(runtime));
    }

    /** Writes whether the class list is narrowed to the caller's declared reach. */
    public void saveOnlyReadable(boolean only) {
        put(ONLY_READABLE, String.valueOf(only));
    }

    public void saveStatementHistoryShowsWrites(boolean writes) {
        put(HISTORY_SHOWS_WRITES, String.valueOf(writes));
    }

    public void saveRerunOpensNewTab(boolean newTab) {
        put(RERUN_NEW_TAB, String.valueOf(newTab));
    }

    public void saveRerunUsesCurrentSession(boolean current) {
        put(RERUN_CURRENT_SESSION, String.valueOf(current));
    }

    /** Writes which tool the panel is showing, for the same reason and at its own moment. */
    public void savePanel(String panel) {
        put(PANEL, panel == null || panel.isBlank() ? DEFAULT_PANEL : panel.trim());
    }

    /**
     * Writes every fact. Failing to remember a layout is never worth failing anything else for.
     *
     * <p>One writer rather than one per fact: all four are written at the same two moments — toggling the
     * browser, and closing the window — and a second writer would be a second chance to write one and
     * forget the others. The cost is three doubles in a row, which {@code WindowLayoutCheck} guards by
     * round-tripping four DISTINCT values, so transposing any two of them fails there rather than on
     * somebody's next launch.
     */
    public void save(boolean browserShowing, double browserWidth, double editorHeight, double classesHeight) {
        Properties properties = read();
        properties.setProperty(BROWSER_SHOWING, String.valueOf(browserShowing));
        properties.setProperty(BROWSER_WIDTH, String.valueOf(browserWidth));
        properties.setProperty(EDITOR_HEIGHT, String.valueOf(editorHeight));
        properties.setProperty(CLASSES_HEIGHT, String.valueOf(classesHeight));
        write(properties);
    }

    private void write(Properties properties) {
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                properties.store(out, "How the KBS read-scope window was arranged. Not sensitive.");
            }
        } catch (IOException | RuntimeException e) {
            // A remembered layout is a convenience; losing one is not worth a failure anywhere else.
        }
    }

    /** One key, read-modify-write, failing quietly for the reason {@link #save} gives. */
    private void put(String key, String value) {
        Properties properties = read();
        properties.setProperty(key, value);
        write(properties);
    }

    private Properties read() {
        Properties properties = new Properties();
        try {
            if (Files.exists(file))
                try (InputStream in = Files.newInputStream(file)) {
                    properties.load(in);
                }
        } catch (IOException | RuntimeException e) {
            // An unreadable layout is no layout: the defaults are a perfectly good window.
        }
        return properties;
    }
}
