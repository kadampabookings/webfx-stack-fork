package dev.webfx.stack.orm.dql.sqlcompiler.sql;

import java.util.ArrayList;
import java.util.List;

/**
 * The parameter slots of ONE statement: who gets which {@code $n} in the SQL it compiles to.
 *
 * <p>A statement has three kinds of parameter and one list of slots:
 * <ol>
 *   <li>the caller's positional {@code $n}, emitted as they stand - they are indexes into the caller's own
 *       array of values, so they occupy slots 1 to {@link #getPositionalCount()};</li>
 *   <li>named parameters ({@code ?name}) and server-supplied terms, each given one slot AFTER that block,
 *       the same slot every time the name recurs. {@link #getNames()} is their names in slot order, which is
 *       what the executor binds by;</li>
 *   <li>unnamed {@code ?} (deprecated), numbered after the positional block in the order they compile.</li>
 * </ol>
 * Kinds 2 and 3 may not meet in one statement: they would be numbered over the same slots.
 *
 * <p><b>One allocator per statement</b>, reached by every build the statement is compiled from through its
 * {@link CompilationContext} - the main select, its subqueries, CTE bodies, union branches, lateral
 * subqueries. This is the one place a slot is handed out. Each of the defects this class replaces was two
 * counters where there should have been one: a list of names per root build (a CTE body and the main select
 * both emitting {@code $1} for different caller terms, 2026-12-06), a count of {@code ?} per root, names
 * numbered from 1 in a write that also used {@code $1}.
 *
 * @author Bruno Salmon
 */
public final class ParameterAllocator {

    /**
     * Said when one statement holds both an unnamed {@code ?} and a named parameter (or a server term, which
     * is bound as one). The two were numbered by separate counters over the same slots, so
     * {@code event=? and ref=?r} emitted {@code $1} for both and one value was bound in place of the other.
     * Refused rather than renumbered: where the names go depends on how many {@code ?} the statement holds,
     * which is only known once all of it is compiled, and {@code ?} is deprecated in favour of {@code $n} -
     * which does mix with names, and is numbered ahead of them.
     */
    public static final String MIXED_PARAMETERS_REFUSED =
        "A statement cannot use both unnamed '?' parameters and named parameters (or server-supplied terms):"
        + " write the unnamed ones as $1, $2, ... instead";

    /**
     * How many slots the caller's own {@code $n} occupy: the highest {@code n} in the statement. Computed
     * BEFORE compilation, by walking the statement (see ExpressionSqlCompiler.positionalParameterCount), since
     * the first name compiled needs it. A walk that misses a {@code $n} yields a count that is too low - which
     * {@link #refuseSlotCollision} turns into a refusal.
     */
    private final int positionalCount;
    private final List<String> names = new ArrayList<>();
    private int anonymousCount;
    private int maxPositionalEmitted;

    public ParameterAllocator(int positionalCount) {
        this.positionalCount = positionalCount;
    }

    public int getPositionalCount() {
        return positionalCount;
    }

    /** The named parameters in slot order: the first is bound to slot {@code positionalCount + 1}. */
    public List<String> getNames() {
        return names;
    }

    /** The slot of a named parameter (or server term): the one it already has, or the next one. */
    public int allocateNamed(String name) {
        if (anonymousCount > 0)
            throw new IllegalArgumentException(MIXED_PARAMETERS_REFUSED);
        int index = names.indexOf(name); // reusing the slot if the name has been used before
        if (index < 0) {
            names.add(name);
            index = names.size() - 1;
        }
        refuseSlotCollision();
        return positionalCount + index + 1;
    }

    /** The slot of the next unnamed {@code ?}: they are numbered in the order they are compiled. */
    public int allocateAnonymous() {
        if (!names.isEmpty())
            throw new IllegalArgumentException(MIXED_PARAMETERS_REFUSED);
        int slot = positionalCount + ++anonymousCount;
        refuseSlotCollision();
        return slot;
    }

    /** Called for every {@code $n} emitted, so that one the positional count did not account for is caught. */
    public void notePositional(int index) {
        if (index > maxPositionalEmitted)
            maxPositionalEmitted = index;
        refuseSlotCollision();
    }

    /**
     * No slot handed to a name or to an unnamed {@code ?} may be one a {@code $n} uses. It holds whenever the
     * positional count is right, so this never fires on a correct compiler - it is what turns "the walk for $n
     * missed a place a parameter can sit" from two values in one slot into a refusal. Four such places were
     * found on 2026-12-07 (inside a function call, under an {@code as}, in an aggregate's order by, in a
     * lateral nested in a subquery), where {@code lower(ref)=lower($1) and ref=?r} emitted $1 twice.
     */
    private void refuseSlotCollision() {
        if (maxPositionalEmitted > positionalCount && (!names.isEmpty() || anonymousCount > 0))
            throw new IllegalStateException("Parameter $" + maxPositionalEmitted + " was not counted when this statement's"
                + " parameters were numbered (" + positionalCount + " counted), so a named parameter would share its slot");
    }
}
