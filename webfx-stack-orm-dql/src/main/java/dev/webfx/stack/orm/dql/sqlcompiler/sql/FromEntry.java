package dev.webfx.stack.orm.dql.sqlcompiler.sql;

/**
 * The ways a table comes to be read by a statement. There are four, and {@link SqlBuild#admitToFrom} is
 * asked about every one of them - it is the single place that decides what read authorization a table gets
 * for being there. A fifth way would be a new constant here, and a decision there.
 *
 * <p>(A lateral subquery is not a fifth: one with a FROM is a select in its own right, whose table is a
 * {@link #ROOT}; one without reads no table.)
 *
 * @author Bruno Salmon
 */
public enum FromEntry {

    /**
     * The entity a select is OF - of any select: the statement's, a subquery's, a CTE body's, a union
     * branch's, a lateral subquery's - and the entity a write targets.
     * Tier-checked as a root; its scope condition is ANDed into the select's WHERE.
     */
    ROOT,

    /**
     * A further base table listed in the FROM clause: {@code from A a, B b}.
     * Gets NO scope condition - there is no join predicate to carry one and it is not the select's own row -
     * so the tier check applied is the strict one: only a table that needs no governance at all may enter
     * this way (see ClientReadTier.Provider#additionalFromRefusalReason).
     */
    COMMA_JOIN,

    /**
     * A CTE read by name in the FROM clause - after a comma, or as what the select is OF. Nothing is asked
     * here, because the rows are not the table's: they are what the CTE's body returned, and that body is a
     * select, whose own table entered as a {@link #ROOT}.
     * Its columns are the body's to name, so for a scoped caller a join may start from such a row only on
     * a column the body selected from the table as it stands (SqlBuild.addJoinCondition).
     */
    CTE_REFERENCE,

    /**
     * A table reached through a foreign key on a dot path: {@code d.person.email}.
     * Its scope condition is ANDed into the join's ON clause. Not tier-checked: the tier decides what a
     * caller may select FROM, and a joined table contributes columns to another entity's row - which
     * columns is the deny list's question, and which rows the scope condition's.
     */
    JOIN
}
