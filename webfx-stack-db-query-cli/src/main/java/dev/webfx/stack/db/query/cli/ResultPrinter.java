package dev.webfx.stack.db.query.cli;

import java.io.PrintStream;

/**
 * Prints a result set as a plain table, and nothing when it was not asked to.
 *
 * <p>Separate from the runner because showing rows is a decision, not a formatting detail. A count answers
 * every invariant this tool evaluates; rows are for the moment an invariant has already failed and somebody
 * needs to see which rows. The tool's default is therefore counts, and the caller opts in to the rest.
 *
 * @author Claude Code
 */
public final class ResultPrinter {

    private ResultPrinter() {}

    /** A count, on its own line, with the statement's own column name. */
    public static void printCount(PrintStream out, String label, long count) {
        out.println(label + ": " + count);
    }

    /**
     * The rows, as a table.
     *
     * <p>Values are printed with {@code String.valueOf}, which is right for a tool whose job is to show what
     * the server actually answered: a formatter that tidied nulls, trimmed strings or localised dates would be
     * deciding what the result looks like, and the result is the evidence.
     */
    public static void printRows(PrintStream out, DqlResult result, int offset) {
        printRows(out, result, offset, false);
    }

    /**
     * @param hideIds drop the id columns DQL prepends. Honoured only when the columns were NAMED, because
     *                knowing which ones are ids is the whole difficulty: without names this would be a
     *                guess, and a column dropped on a guess is a wrong answer nobody can see.
     */
    public static void printRows(PrintStream out, DqlResult result, int offset, boolean hideIds) {
        int rows = result.rowCount();
        if (rows == 0) {
            out.println("(no rows)");
            return;
        }
        Grid grid = asGrid(result, hideIds);
        if (grid.headers().length == 0) {
            out.println("(every column was an id, and --no-ids dropped them all)");
            return;
        }
        printGrid(out, grid.headers(), grid.rows());
        out.println("(" + rows + " row" + (rows == 1 ? "" : "s")
                    + (offset > 0 ? ", from offset " + offset : "")
                    + " — a row count is NOT a count; run the count form for that)");
        // WHAT THE UNNAMED COLUMNS ARE. Said once, under the table, because the alternative is an operator
        // counting the columns they asked for, finding more, and wondering what the tool added. It added
        // nothing: Modality's DQL prepends each entity's id to the select list, and this path carries no
        // column names, so the headings are this class's own invention.
        //
        // They are NOT hidden, and that is the deliberate half. Knowing which columns were asked for means
        // parsing DQL, which this module has no compiler for, and dropping a column on a guess is the same
        // failure as reading a count from the wrong one: output that looks right and is not.
        if (!result.hasColumnNames() && result.hasDerivedColumnNames())
            out.println("(the server names no columns; these headings were worked out by compiling the"
                        + " statement here, and are used only because the compiled mapping accounted for"
                        + " exactly these columns. The id columns are DQL's own — it prepends each"
                        + " entity's id to the select list.)");
        else if (!result.hasColumnNames())
            out.println("(the server named no columns, so these headings are positions. Modality's DQL"
                        + " prepends each entity's id to the select list, so a query for two fields can"
                        + " come back with four columns — nothing here was added by this tool.)");
    }

    /** Headers and cells, however a result was read — what a grid prints and what an export renders. */
    public record Grid(String[] headers, java.util.List<String[]> rows) {
    }

    /**
     * A raw result as headers and cells, with the id columns dropped when asked.
     *
     * <p>Public because an export has to see exactly what the grid shows. Printing and exporting from two
     * different extractions is how a file comes to hold a column the screen did not, or to lose one it
     * did — and the file is the copy somebody keeps.
     */
    public static Grid asGrid(DqlResult result, boolean hideIds) {
        int[] shown = shownColumns(result, hideIds);
        String[] headers = new String[shown.length];
        for (int c = 0; c < shown.length; c++)
            headers[c] = result.columnName(shown[c]);
        java.util.List<String[]> rows = new java.util.ArrayList<>();
        for (int r = 0; r < result.rowCount(); r++) {
            String[] cells = new String[shown.length];
            for (int c = 0; c < shown.length; c++)
                cells[c] = String.valueOf(result.value(r, shown[c]));
            rows.add(cells);
        }
        return new Grid(headers, rows);
    }

    /**
     * The column indexes to print: all of them, or all but the ids.
     *
     * <p>An id column is one NAMED {@code id} or {@code <something>.id}, which is only knowable because the
     * statement was compiled here. With no names there is nothing to recognise, so {@code --no-ids} drops
     * nothing rather than guessing at positions — the request is quietly fuller than asked, which is the
     * safe direction, and the note under the table says the names are missing.
     */
    private static int[] shownColumns(DqlResult result, boolean hideIds) {
        int columns = result.columnCount();
        if (!hideIds || !(result.hasColumnNames() || result.hasDerivedColumnNames())) {
            int[] all = new int[columns];
            for (int c = 0; c < columns; c++)
                all[c] = c;
            return all;
        }
        int[] kept = new int[columns];
        int count = 0;
        for (int c = 0; c < columns; c++) {
            String name = result.columnName(c);
            if (!"id".equals(name) && !name.endsWith(".id"))
                kept[count++] = c;
        }
        int[] trimmed = new int[count];
        System.arraycopy(kept, 0, trimmed, 0, count);
        return trimmed;
    }

    /**
     * Headers, a rule, and rows, each column as wide as its widest cell.
     *
     * <p>Public because the model description prints through it too. One grid renderer, so a field and a
     * result line up the same way and nobody has to notice which command produced which.
     */
    public static void printGrid(PrintStream out, String[] headers, java.util.List<String[]> rows) {
        int[] widths = new int[headers.length];
        for (int c = 0; c < headers.length; c++)
            widths[c] = headers[c].length();
        for (String[] cell : rows)
            for (int c = 0; c < headers.length; c++)
                widths[c] = Math.max(widths[c], cell[c].length());
        out.println(row(headers, widths));
        out.println(separator(widths));
        for (String[] cell : rows)
            out.println(row(cell, widths));
    }

    /** The table a UI client would draw: the select-clause expressions, evaluated against rebuilt entities. */
    public static void printEntityTable(PrintStream out, DqlEntityTable.Table table, int rowCount) {
        printGrid(out, table.headers(), java.util.List.of(table.cells()));
        out.println("(" + rowCount + " row" + (rowCount == 1 ? "" : "s")
                    + " — the columns are the select clause's own expressions, evaluated against entities"
                    + " rebuilt here, exactly as a Java or GWT client draws them.)");
    }

    private static String row(String[] cells, int[] widths) {
        StringBuilder line = new StringBuilder();
        for (int c = 0; c < cells.length; c++) {
            if (c > 0)
                line.append("  ");
            line.append(pad(cells[c], widths[c]));
        }
        return line.toString().stripTrailing();
    }

    private static String separator(int[] widths) {
        StringBuilder line = new StringBuilder();
        for (int c = 0; c < widths.length; c++) {
            if (c > 0)
                line.append("  ");
            line.append("-".repeat(widths[c]));
        }
        return line.toString();
    }

    private static String pad(String value, int width) {
        return value.length() >= width ? value : value + " ".repeat(width - value.length());
    }
}
