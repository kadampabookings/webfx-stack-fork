package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.db.query.QueryResult;
import dev.webfx.stack.db.query.QueryResultBuilder;

import java.util.List;

/**
 * That an exported row survives the data that is actually in this database.
 *
 * <h3>Why this is worth a check of its own</h3>
 *
 * <p>Centres are called things like "Akanishta Buddhist Centre - Cheltenham, UK". Addresses hold
 * newlines. Names hold apostrophes and quotes. Every one of those, joined naively, shifts each later
 * value one column to the left — and a row that reads plausibly in the wrong columns is worse than one
 * that fails to parse, because nobody re-checks a spreadsheet that opened cleanly. This is the failure
 * that would be found months later, by somebody acting on a number from the wrong column.
 *
 * @author Claude Code
 */
public final class ExportCheck {

    private static int pass, fail;

    public static void main(String[] args) {
        section("A value is quoted when it has to be, and not otherwise");
        check("a plain value is left alone",
              "Cheltenham".equals(DelimitedText.escape("Cheltenham", DelimitedText.COMMA)));
        check("a value holding the separator is quoted",
              "\"Centre - Cheltenham, UK\"".equals(
                  DelimitedText.escape("Centre - Cheltenham, UK", DelimitedText.COMMA)));
        check("a quote inside is doubled, and the value quoted",
              "\"the \"\"old\"\" hall\"".equals(DelimitedText.escape("the \"old\" hall", DelimitedText.COMMA)));
        check("a newline forces quoting, so an address stays in one field",
              "\"12 High St\nCheltenham\"".equals(
                  DelimitedText.escape("12 High St\nCheltenham", DelimitedText.COMMA)));
        check("a carriage return does too",
              DelimitedText.escape("a\rb", DelimitedText.COMMA).startsWith("\""));
        check("null is empty, not the word null",
              "".equals(DelimitedText.escape(null, DelimitedText.COMMA)));

        section("TSV is quoted on the same rule, not on none");
        check("a comma does NOT force quoting in TSV",
              "Centre, UK".equals(DelimitedText.escape("Centre, UK", DelimitedText.TAB)));
        check("but a tab inside a value does",
              "\"a\tb\"".equals(DelimitedText.escape("a\tb", DelimitedText.TAB)));

        section("A whole result, rendered");
        String csv = DelimitedText.render(new String[]{"name", "country.name"},
            List.of(new String[]{"Akanishta Buddhist Centre - Cheltenham, UK", "United Kingdom"},
                    new String[]{"the \"old\" hall", "Japan"}),
            DelimitedText.COMMA);
        check("the header line comes first", csv.startsWith("name,country.name\n"));
        check("every line ends with a newline", csv.endsWith("\n"));
        check("three lines for a header and two rows", csv.split("\n", -1).length == 4);
        check("a comma inside a value did not become a column",
              csv.contains("\"Akanishta Buddhist Centre - Cheltenham, UK\",United Kingdom"));

        section("And it is the SAME rows the grid shows");
        // Built through the real QueryResult, so this exercises the extraction an export shares with the
        // screen rather than a convenient stand-in for it.
        QueryResultBuilder builder = QueryResultBuilder.create(2, new String[]{"id", "name"});
        builder.setValue(0, 0, 1);
        builder.setValue(0, 1, "Centre, Cheltenham");
        builder.setValue(1, 0, 2);
        builder.setValue(1, 1, "Centre Osaka");
        QueryResult queryResult = builder.build();
        DqlResult result = new DqlResult(queryResult);

        ResultPrinter.Grid all = ResultPrinter.asGrid(result, false);
        check("every column is there when ids are kept", all.headers().length == 2);
        check("and every row", all.rows().size() == 2);
        ResultPrinter.Grid noIds = ResultPrinter.asGrid(result, true);
        check("--no-ids drops the id column", noIds.headers().length == 1
                                              && "name".equals(noIds.headers()[0]));
        String exported = DelimitedText.render(noIds.headers(), noIds.rows(), DelimitedText.COMMA);
        check("the export carries exactly those columns",
              "name\n\"Centre, Cheltenham\"\nCentre Osaka\n".equals(exported));

        section("Which hosts an export may leave without being asked about");
        check("staging is recognised", ServerEndpoint.isRecognisedEnvironment("wss://staging.example.org"));
        check("localhost is recognised", ServerEndpoint.isRecognisedEnvironment("http://localhost:8080"));
        check("a .test host is recognised", ServerEndpoint.isRecognisedEnvironment("ws://kbs.test:8080"));
        // Everything else needs --confirm-export. Production is only the most obvious member of that set:
        // the rule recognises two kinds and treats every other host as the real thing, so a second
        // environment stood up tomorrow is gated from its first day rather than from the day somebody
        // remembers to add it here.
        check("production is not", !ServerEndpoint.isRecognisedEnvironment("wss://kadampabookings.org:443"));
        check("nor is an unknown host",
              !ServerEndpoint.isRecognisedEnvironment("wss://something-else.example.com"));
        check("nor is a missing one", !ServerEndpoint.isRecognisedEnvironment(null));

        System.out.println();
        System.out.println("ExportCheck: " + pass + " passed, " + fail + " failed");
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
