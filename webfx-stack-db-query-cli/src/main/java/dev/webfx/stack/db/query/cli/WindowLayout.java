package dev.webfx.stack.db.query.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * How the window was arranged last time: whether the model browser was showing, and how wide.
 *
 * <h3>Not a secret, and said so</h3>
 *
 * <p>This holds a boolean and a fraction. No statement, no hostname, no session — so unlike the pad of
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

    /** What a window that has never been arranged gets: the browser open, at a third of the width. */
    public static final boolean DEFAULT_SHOWING = true;
    public static final double DEFAULT_WIDTH = 0.3;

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

    /** Writes both facts. Failing to remember a layout is never worth failing anything else for. */
    public void save(boolean browserShowing, double browserWidth) {
        Properties properties = read();
        properties.setProperty(BROWSER_SHOWING, String.valueOf(browserShowing));
        properties.setProperty(BROWSER_WIDTH, String.valueOf(browserWidth));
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
