package dev.webfx.stack.orm.expression.terms.function;

import java.util.function.Supplier;

/**
 * Says, while it is in force on a thread, that the text being parsed comes from the domain model and not
 * from whoever sent the statement - so that a {@link Call} built meanwhile can record which of the two wrote it.
 *
 * <h3>Why a call needs to know who wrote it</h3>
 *
 * <p>A function is a name the database runs, and what it does there is invisible to everything that reads a
 * statement: the row scope, the tier rule and the column gate all judge classes and columns, and a function
 * that reads a table from inside Postgres names neither. {@code interpret_brackets} is one - given a booking
 * id it returns that booking's names, email and cart link - so until 2026-12-30 a caller with no session
 * could write {@code select interpret_brackets('[email]', 123, 'en') from Event} and be answered. The same
 * function is legitimate where the MODEL applies it: {@code Document.plainOptions} is defined over it, with
 * the row's own id, on a row the scope has already limited.
 *
 * <p>The two are the same node to the compiler. What tells them apart is where the text came from, and the
 * only moment that is known is when the parser READS it. So {@code CallBuilder} asks this as it is
 * constructed, by the parser action that read the call, and hands the answer to the {@link Call} it later
 * builds. It travels with the node from there: a client's call stays a client's call wherever it is
 * compiled, including as the argument of an inline function whose body the model wrote.
 *
 * <p><b>Read time, not build time.</b> Builders build lazily, and a model field's parse can be what first
 * builds a CLIENT's builder: some field definitions name an alias ({@code d}, {@code dl}) that resolves
 * through the thread's resolver stack to the client's own {@code ... as d}. Asked at build time, the
 * client's call under that alias would have been taken for the model's.
 *
 * <h3>The default is "the client wrote it"</h3>
 *
 * <p>Only {@code DomainField.getExpression()} enters this, around the parse of a field's own definition.
 * Anything parsed outside it is treated as client text. So a path nobody thought of - a function body, a
 * definition parsed some other way - is held to the client's list rather than excused from it.
 *
 * <p>A depth and not a flag, because a field's definition can name another field whose definition has not
 * been parsed yet. Per thread, like {@code ThreadLocalReferenceResolver}: the server parses on many.
 *
 * @author Claude Code
 */
public final class ModelDefinedParsing {

    private static final ThreadLocal<int[]> DEPTH = new ThreadLocal<>();

    private ModelDefinedParsing() {}

    /** Runs {@code parse} as a parse of the model's own text. Restores the previous state even if it throws. */
    public static <T> T parsing(Supplier<T> parse) {
        int[] depth = DEPTH.get();
        if (depth == null)
            DEPTH.set(depth = new int[1]);
        depth[0]++;
        try {
            return parse.get();
        } finally {
            depth[0]--;
        }
    }

    /** Whether the thread is, right now, parsing the model's own text. */
    public static boolean isActive() {
        int[] depth = DEPTH.get();
        return depth != null && depth[0] > 0;
    }
}
