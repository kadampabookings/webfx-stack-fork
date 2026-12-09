package dev.webfx.stack.db.query.cli;

import dev.webfx.stack.orm.datasourcemodel.service.DataSourceModelService;
import dev.webfx.stack.orm.domainmodel.DataSourceModel;
import dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlCompiled;

import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;

/**
 * The {@code $n} placeholders a DQL statement uses, and what a typed value becomes when it fills one.
 *
 * <h3>Why both halves live here rather than in a front end</h3>
 *
 * <p>The terminal fills them from repeated {@code --param} options and the window from a dialog, but what
 * reaches the server has to be identical or the two answer differently to the same statement. The coercion
 * is the half that would bite: a query parameter is a RAW SCALAR and the server coerces nothing, so an id
 * sent as {@code "1963"} does not match an id column — it fails server-side, and in the worst case matches
 * nothing and looks like an empty result.
 *
 * @author Claude Code
 */
public final class QueryParameters {

    private QueryParameters() {
    }

    /**
     * What a statement asks to be given, and why it cannot be.
     *
     * @param positionalCount how many {@code $n} it uses
     * @param names           the {@code ?name} parameters in binding order, or null when it uses none
     * @param fromParser      whether the compiler answered, as opposed to the fallback scan
     * @param problem         why these cannot be filled, or null
     */
    public record Found(int positionalCount, List<String> names, List<String> labels, boolean fromParser,
                        String problem) {

        /** Whether this statement's values travel by name rather than by position. */
        public boolean isNamed() {
            return names != null && !names.isEmpty();
        }

        /** How many values a run must supply. */
        public int count() {
            return isNamed() ? names.size() : positionalCount;
        }

        /**
         * What to call the n-th value on screen, <b>in the spelling the statement used</b>.
         *
         * <p>{@code :fa} is shown for {@code :fa} and {@code ?fa} for {@code ?fa}, because a dialog that
         * answers a statement with a different spelling of its own parameter is renaming the operator's
         * work back at them — and the first version did exactly that, labelling {@code :fa} as
         * {@code ?fa}. The NAME is what travels; this is only what is printed.
         */
        public String label(int index) {
            if (labels != null && index < labels.size())
                return labels.get(index);
            return isNamed() ? NAMED_PREFIX + names.get(index) : "$" + (index + 1);
        }
    }

    /**
     * The spelling a name is shown with when the statement cannot be consulted.
     *
     * <p>{@code :} rather than {@code ?}: DQL accepts both, and {@code :} is the form KBS3 prefers, because
     * {@code ?} also opens the {@code ?.} operator and a syntax reads better when one character means one
     * thing. {@code ?name} is the KBS2 inheritance.
     */
    private static final String NAMED_PREFIX = ":";

    /**
     * What a statement asks to be given, <b>according to the compiler the server itself runs</b>.
     *
     * <h3>Why not the text scan below</h3>
     *
     * <p>Because the text does not say what a parameter is. DQL has positional {@code $1} and named
     * parameters written EITHER {@code :name} or {@code ?name} — {@code :} being the form KBS3 prefers,
     * since {@code ?} also opens the {@code ?.} operator — and a scan that knows only the first sends a
     * named statement with no values at all, which fails at the server rather than asking the operator for
     * anything. The scan is also
     * blind to {@code --} comments and to every quoting rule it was not told about, and each of those is a
     * miscount that produces a query which RUNS and answers about something else.
     * {@code parseAndCompileSelect} is the same path the server takes, so what is detected here cannot
     * disagree with what will be bound there.
     *
     * <p><b>The scan survives as a fallback</b>, for a statement the model cannot parse — one being typed,
     * or a model not loaded yet. A parse failure must not make the dialog unavailable: the server stays the
     * judge of whether a statement is valid, and a refusal from here would be this tool overruling it.
     */
    public static Found of(Object dataSourceId, String dql) {
        try {
            DataSourceModel model = DataSourceModelService.getDataSourceModel(dataSourceId);
            if (model != null) {
                SqlCompiled compiled = model.parseAndCompileSelect(dql);
                if (compiled != null) {
                    List<String> names = compiled.getParameterNames();
                    if (names != null && names.isEmpty())
                        names = null;
                    int positional = compiled.getPositionalParameterCount();
                    return new Found(positional, names, labelsFor(dql, names), true,
                                     transportProblem(names, positional));
                }
            }
        } catch (Exception cannotParseYet) {
            // Deliberately quiet: see the note above. The scan answers instead.
        }
        return new Found(count(dql), null, null, false, problem(dql));
    }

    /**
     * The values a WRITE binds, from the scan alone — never from the select compiler.
     *
     * <h3>Asking {@link #of} would be asking the one source that cannot answer</h3>
     *
     * <p>{@code of} goes to {@code parseAndCompileSelect}, which an {@code update} throws out of. It
     * recovers by scanning, so the ANSWER is already right; what is wrong is the journey. The parser
     * logs the failure before throwing, so every write a window binds prints a red parse error about a
     * statement that is perfectly valid and is about to be sent. Scanning directly skips the attempt.
     *
     * <p>The names are null here and that is not a gap: a write binds by position, because
     * {@code SubmitArgument} carries no parameter names. A {@code :name} in a write is refused
     * elsewhere, by name, rather than being counted into a dialog that could not bind it.
     */
    public static Found ofWrite(String dql) {
        return new Found(count(dql), null, null, false, problem(dql));
    }

    /**
     * Each name as the statement spelled it, for showing back to the operator.
     *
     * <p>The compiler answers with bare names — {@code fa} — because the prefix is syntax and not part of
     * the parameter. Both spellings reach the same name, so the only way to print the one that was written
     * is to look. Display only: a wrong guess here mislabels a box and binds nothing differently.
     */
    static List<String> labelsFor(String dql, List<String> names) {   // package-private: the check calls it
        if (names == null)
            return null;
        List<String> labels = new java.util.ArrayList<>(names.size());
        for (String name : names)
            labels.add((spelledWith(dql, ':', name) ? ":"
                        : spelledWith(dql, '?', name) ? "?"
                        : NAMED_PREFIX) + name);
        return labels;
    }

    /**
     * Whether the statement writes this name after that character, outside any quoted string.
     *
     * <p>Two things it must not mistake for a parameter, and both appear in real statements: a
     * {@code ::text} cast, whose second colon is followed by a word, and the {@code ?.} operator, whose
     * next character is a dot rather than a name. The first is excluded by refusing a doubled colon, the
     * second falls out of requiring the name to follow immediately.
     */
    private static boolean spelledWith(String dql, char prefix, String name) {
        if (dql == null || name == null || name.isEmpty())
            return false;
        boolean inString = false;
        for (int i = 0; i < dql.length(); i++) {
            char c = dql.charAt(i);
            if (c == '\'') {
                inString = !inString;
                continue;
            }
            if (inString || c != prefix)
                continue;
            if (prefix == ':' && (i > 0 && dql.charAt(i - 1) == ':'
                                  || i + 1 < dql.length() && dql.charAt(i + 1) == ':'))
                continue;   // a cast, not a parameter
            if (!dql.startsWith(name, i + 1))
                continue;
            int after = i + 1 + name.length();
            if (after >= dql.length() || !isNameCharacter(dql.charAt(after)))
                return true;   // and not merely the start of a longer name
        }
        return false;
    }

    /**
     * The named parameters a statement SPELLS, found by looking rather than by compiling.
     *
     * <h3>Why looking, when there is a compiler right there</h3>
     *
     * <p>{@link #of} asks {@code parseAndCompileSelect}, which is a select's method. A write never
     * reaches it: an {@code update} throws, {@code of} falls back to counting {@code $n} in the text,
     * and a write's {@code :name} is invisible to the result. Invisible is the dangerous word — nothing
     * asks for its value, so the statement goes out with a name nothing has bound.
     *
     * <p>The same scan as {@link #spelledWith}, read the other way round: there the name is known and
     * the question is whether it is written that way; here the names are what is being collected. Both
     * exclusions are kept and both are real — {@code ::text} is a cast, {@code ?.} is an operator.
     */
    public static List<String> namesIn(String dql) {
        List<String> found = new java.util.ArrayList<>();
        if (dql == null)
            return found;
        boolean inString = false;
        for (int i = 0; i < dql.length(); i++) {
            char c = dql.charAt(i);
            if (c == '\'') {
                inString = !inString;
                continue;
            }
            if (inString || c != ':' && c != '?')
                continue;
            if (c == ':' && (i > 0 && dql.charAt(i - 1) == ':'
                             || i + 1 < dql.length() && dql.charAt(i + 1) == ':'))
                continue;   // a cast, not a parameter
            int end = i + 1;
            while (end < dql.length() && isNameCharacter(dql.charAt(end)))
                end++;
            if (end == i + 1)
                continue;   // "?." and a bare colon name nothing
            String name = dql.substring(i + 1, end);
            if (!found.contains(name))
                found.add(name);
            i = end - 1;
        }
        return found;
    }

    private static boolean isNameCharacter(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    /**
     * Why a client cannot send these values, or null.
     *
     * <h3>Names or positions, never both</h3>
     *
     * <p>A {@code QueryArgument} carries one array of values and one parallel array of names, so it names
     * all of its values or none of them. The COMPILER supports mixing — named parameters are numbered past
     * the highest {@code $n} precisely so that the server can add its own terms to a client's statement,
     * which is what read-scope injection does — but no client can supply both halves.
     *
     * <h3>No dotted name</h3>
     *
     * <p>{@code ?selectedEvent.name} is a KBS2 form the server resolves through a domain reader rather than
     * from a bound value, so a client sending it as a value is asking for something other than what it
     * looks like. Refused here as well as in {@link ClientPath}, which is the floor under every argument:
     * this one is only so that the operator reads it before a dialog opens rather than after.
     */
    private static String transportProblem(List<String> names, int positionalCount) {
        if (names == null || names.isEmpty())
            return null;
        if (positionalCount > 0)
            return "This statement mixes $n and ?name parameters. A query argument names all of its values"
                   + " or none, so a client cannot send both. Use one syntax throughout.";
        for (String name : names)
            if (name != null && name.indexOf('.') >= 0)
                return "'?" + name + "' is a dotted name, which the server resolves for itself rather than"
                       + " from a value this tool could bind. Name a plain parameter, or write the term in"
                       + " the statement.";
        return null;
    }

    /**
     * Every {@code $n} in a statement, in order, ignoring anything inside a quoted string.
     *
     * <h3>Why the quotes are tracked rather than regex-matched</h3>
     *
     * <p>{@code where note = 'costs $20'} contains {@code $20}, and a scan that counted it would ask the
     * operator for twenty values and send the server a statement with one placeholder and twenty
     * parameters. A tokenizer that knows only about {@code '} is enough for DQL and is not clever: SQL's
     * doubled {@code ''} escape toggles the state twice, which lands back inside the string, so it needs no
     * case of its own.
     */
    public static SortedSet<Integer> used(String dql) {
        TreeSet<Integer> found = new TreeSet<>();
        if (dql == null)
            return found;
        boolean inString = false;
        for (int i = 0; i < dql.length(); i++) {
            char c = dql.charAt(i);
            if (c == '\'') {
                inString = !inString;
                continue;
            }
            if (inString || c != '$')
                continue;
            int end = i + 1;
            while (end < dql.length() && Character.isDigit(dql.charAt(end)))
                end++;
            if (end > i + 1) {
                try {
                    found.add(Integer.valueOf(dql.substring(i + 1, end)));
                } catch (NumberFormatException absurdlyLong) {
                    // Not a placeholder anybody meant. Left out rather than guessed at.
                }
                i = end - 1;
            }
        }
        return found;
    }

    /** How many values a statement needs: the highest {@code $n} it uses, or 0. */
    public static int count(String dql) {
        SortedSet<Integer> used = used(dql);
        return used.isEmpty() ? 0 : used.last();
    }

    /**
     * Why a statement's placeholders cannot be filled in order, or null when they can.
     *
     * <p>A GAP IS NOT COSMETIC. Parameters are positional: a statement using {@code $1} and {@code $3} gets
     * two values, and the second one fills {@code $2} — which does not exist — so {@code $3} is left unbound
     * and every value after a gap is attached to the wrong placeholder. Refused with the reason, because
     * the alternative is a query that runs and answers about something else.
     */
    public static String problem(String dql) {
        SortedSet<Integer> used = used(dql);
        if (used.isEmpty())
            return null;
        if (used.first() < 1)
            return "$" + used.first() + " is not a parameter: they are numbered from $1.";
        int highest = used.last();
        for (int i = 1; i <= highest; i++)
            if (!used.contains(i))
                return "The statement uses $" + highest + " but never $" + i + "."
                       + " Parameters are positional, so a gap shifts every value after it onto the"
                       + " wrong placeholder.";
        return null;
    }

    /**
     * A typed value as a bind parameter.
     *
     * <p>Numbers as numbers, for the reason in the class note. Nothing cleverer: no dates, no booleans, no
     * nulls. Each would be a guess about what the operator meant by a string, and a wrong guess here is a
     * query that answers about something else without saying so.
     */
    public static Object asValue(String typed) {
        if (typed == null)
            return null;
        String trimmed = typed.strip();
        try {
            return Integer.valueOf(trimmed);
        } catch (NumberFormatException notAnInt) {
            try {
                return Long.valueOf(trimmed);
            } catch (NumberFormatException notALong) {
                return typed;
            }
        }
    }
}
