package dev.webfx.stack.db.query.cli;

import java.util.List;

/**
 * A result as text a spreadsheet will read: comma-separated for a file, tab-separated for a paste.
 *
 * <h3>Why this is a class and not a {@code String.join}</h3>
 *
 * <p>Because the data is people's. A centre called "Akanishta Buddhist Centre - Cheltenham, UK" contains
 * the separator; an address contains newlines; a name can contain an apostrophe or a quote. Joined
 * naively, each of those silently shifts every later value one column left, and a row that reads
 * plausibly in the wrong columns is worse than one that fails to parse — nobody checks a spreadsheet that
 * opened cleanly.
 *
 * <p>So the escaping is RFC 4180's, applied the same way to both forms: a value is quoted when it holds
 * the separator, a quote or a line break, and a quote inside it is doubled. Tab-separated output is
 * quoted on the same rule rather than on none, which is stricter than most tools are and is why a pasted
 * value containing a tab survives.
 *
 * <h3>One definition, two front ends</h3>
 *
 * <p>The terminal writes CSV to stdout for redirecting, and the window puts TSV on the clipboard because
 * that is what spreadsheets paste natively. Those are different separators and the same rules; written
 * twice they would be the same rules only until somebody fixed one of them.
 *
 * @author Claude Code
 */
public final class DelimitedText {

    public static final char COMMA = ',';
    public static final char TAB = '\t';

    private DelimitedText() {
    }

    /** Headers then rows, each line terminated with \n, ready to write or to put on a clipboard. */
    public static String render(String[] headers, List<String[]> rows, char separator) {
        StringBuilder text = new StringBuilder();
        if (headers != null)
            appendRow(text, headers, separator);
        if (rows != null)
            for (String[] row : rows)
                appendRow(text, row, separator);
        return text.toString();
    }

    private static void appendRow(StringBuilder text, String[] cells, char separator) {
        for (int c = 0; c < cells.length; c++) {
            if (c > 0)
                text.append(separator);
            text.append(escape(cells[c], separator));
        }
        text.append('\n');
    }

    /**
     * One value, quoted only when it has to be.
     *
     * <p>Null becomes empty rather than the four letters {@code null}, which would be indistinguishable in
     * a spreadsheet from somebody actually called that.
     */
    public static String escape(String value, char separator) {
        if (value == null)
            return "";
        boolean mustQuote = value.indexOf(separator) >= 0 || value.indexOf('"') >= 0
                            || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0;
        if (!mustQuote)
            return value;
        return '"' + value.replace("\"", "\"\"") + '"';
    }
}
