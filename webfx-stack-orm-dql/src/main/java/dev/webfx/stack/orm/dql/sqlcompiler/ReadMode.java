package dev.webfx.stack.orm.dql.sqlcompiler;

/**
 * What a read is compiled FOR: its SQL alone, or its SQL and what is needed to turn the rows into entities.
 *
 * <p>These were three booleans passed side by side through every entry point - {@code true, true,
 * compileExpressions} here, {@code false, false, false} there - which a caller could only get right by
 * counting commas. Only two combinations were ever asked for from outside the compiler, and they are the
 * two this class offers: {@link #SQL_ONLY} and {@link #entities(boolean)}.
 *
 * <p>The mode never changes which rows a statement returns or which tables it may read: scope and tier
 * depend on the scope token alone. It changes the select list (and so the joins the select list brings).
 */
public final class ReadMode {

    /** The SQL of the statement as written: no row-to-entity mapping, no foreign display fields. */
    public static final ReadMode SQL_ONLY = new ReadMode(false, false, false);

    private static final ReadMode ENTITIES = new ReadMode(true, true, false);
    private static final ReadMode ENTITIES_COMPILING_EXPRESSIONS = new ReadMode(true, true, true);

    /**
     * The SQL to load entities: a row-to-entity mapping is generated, and a foreign key brings the foreign
     * fields its class declares for display.
     *
     * @param compileExpressions true to compile a computed field (an expression field of the domain model)
     *                           into the SQL as it stands, false to read the persistent fields it is made of
     *                           and leave the computing to the client
     */
    public static ReadMode entities(boolean compileExpressions) {
        return compileExpressions ? ENTITIES_COMPILING_EXPRESSIONS : ENTITIES;
    }

    /**
     * Any combination, for the compiler itself: a subquery inherits whatever its parent expression was being
     * compiled with at that point, which is not always one of the two modes above.
     */
    static ReadMode of(boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions) {
        return new ReadMode(generateQueryMapping, readForeignFields, compileExpressions);
    }

    private final boolean generateQueryMapping;
    private final boolean readForeignFields;
    private final boolean compileExpressions;

    private ReadMode(boolean generateQueryMapping, boolean readForeignFields, boolean compileExpressions) {
        this.generateQueryMapping = generateQueryMapping;
        this.readForeignFields = readForeignFields;
        this.compileExpressions = compileExpressions;
    }

    public boolean isGenerateQueryMapping() {
        return generateQueryMapping;
    }

    public boolean isReadForeignFields() {
        return readForeignFields;
    }

    public boolean isCompileExpressions() {
        return compileExpressions;
    }
}
