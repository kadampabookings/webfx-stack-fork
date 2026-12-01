package dev.webfx.stack.db.query.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * How the window was arranged last time: whether the model browser was showing, how wide, and where each
 * of the two bars inside the window was left.
 *
 * <h3>Not a secret, and said so</h3>
 *
 * <p>This holds a boolean and three fractions. No statement, no hostname, no session — so unlike the pad of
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
        try {
            Files.createDirectories(file.getParent());
            try (OutputStream out = Files.newOutputStream(file)) {
                properties.store(out, "How the KBS read-scope window was arranged. Not sensitive.");
            }
        } catch (IOException | RuntimeException e) {
            // A remembered layout is a convenience; losing one is not worth a failure anywhere else.
        }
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
