package dev.webfx.stack.orm.dql.sqlcompiler.sql;

import dev.webfx.platform.util.Strings;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/**
 * The clauses of ONE select or write, as they are being compiled: the text of each, and for WHERE the
 * conditions ANDed onto what the statement's author wrote.
 *
 * <p><b>What is structured here and what is not.</b> Inside a clause, SQL is text: the term compilers append
 * to the clause's buffer as they walk an expression ({@link #prepareAppend}), and nothing here knows where
 * one operand ends and the next begins. BETWEEN the parts of a statement it is structure, and three things
 * are done here by construction rather than by editing that text (History: H-10):
 * <ol>
 *   <li><b>WHERE is the author's filter AND a list of conditions</b> ({@link #andWhere}, {@link #where}).
 *       The parenthesisation is what makes a read-scope condition bind the whole filter
 *       ({@code A or B and scope} reads a whole table), so it is a rule of how a WHERE is rendered rather
 *       than an edit somebody has to get right.</li>
 *   <li><b>Compiling an expression off to the side</b> ({@link #detached}) - to get its SQL without it
 *       landing in the statement - is one method, which puts the clause back in a finally.</li>
 *   <li><b>What KIND of statement this is</b> is asked of the build, which knows; it is not read off
 *       which buffers happen to exist.</li>
 * </ol>
 *
 * <p><b>Still text, and handled as text</b> - know these before trusting a clause's structure further than
 * the three points above:
 * <ul>
 *   <li>the SELECT list is one text, split back into columns by {@link SqlBuild#getSelectColumns} for a
 *       union's order by, whose keys are then matched against those columns by string comparison. One
 *       expression of the select list compiles to zero, one or several columns (a foreign key brings its
 *       display fields, a column already read is not repeated), so the caller that starts a column does
 *       not know how many it started;</li>
 *   <li>a subquery is rendered to a string and appended to its parent's clause, frozen;</li>
 *   <li>a scalar lateral subquery is assembled by hand around the detached text of each field, compiled as
 *       VALUES - so a column in it has no table alias.</li>
 * </ul>
 *
 * @author Bruno Salmon
 */
final class SqlClauses {

    private final HashMap<SqlClause, StringBuilder> texts = new HashMap<>();
    /** Conditions ANDed onto the author's own WHERE, each rendered in parentheses. Null when there is none. */
    private List<String> whereConditions;

    /**
     * The buffer of a clause, ready for the next piece of SQL: {@code separator} is appended first when the
     * clause already holds something that is not itself an opening - the same separator, or a {@code (} or
     * {@code [} just written by the caller around what it is about to compile. That last rule is how a
     * separator such as {@code ", "} or {@code " and "} lands BETWEEN operands and never before the first.
     *
     * <p>The buffer is returned for the caller to append to, and callers do keep it across the compilation of
     * their operands (to close a parenthesis afterwards). That is safe because a clause has one buffer for
     * the life of the build, except inside {@link #detached} - whose buffer is gone when it returns.
     */
    StringBuilder prepareAppend(SqlClause clause, String separator) {
        StringBuilder text = texts.computeIfAbsent(clause, k -> new StringBuilder());
        if (Strings.isNotEmpty(separator) && Strings.isNotEmpty(text) && !endsWith(text, separator) && !endsWith(text, "(") && !endsWith(text, "["))
            text.append(separator);
        return text;
    }

    /** What has been compiled into a clause so far; null when nothing was. For WHERE, use {@link #where}. */
    StringBuilder text(SqlClause clause) {
        return texts.get(clause);
    }

    /**
     * Runs {@code compilation} with {@code clause} empty, and returns the SQL it compiled into that clause -
     * leaving the clause, and every other, as it was. For SQL that is wanted as text and placed by the
     * caller: a scope condition, a union's order-by key, a field of a scalar lateral subquery.
     *
     * <p>The clause is not a detail: it is what the term compilers are told they are compiling for, and
     * they behave accordingly. A column is emitted WITHOUT its table alias in INSERT, VALUES and UPDATE
     * (SqlBuild.addColumnInClause), and wrapped in min() in a grouped SELECT or ORDER BY. So a condition
     * that must come out qualified is detached as HAVING - the clause with no such rule - and never as
     * VALUES, where a scope condition's column would lose its alias and silently read as the outer table's.
     */
    String detached(SqlClause clause, Runnable compilation) {
        StringBuilder previous = texts.put(clause, new StringBuilder());
        try {
            compilation.run();
            return texts.get(clause).toString();
        } finally {
            if (previous != null)
                texts.put(clause, previous);
            else
                texts.remove(clause);
        }
    }

    /**
     * ANDs a condition onto the WHERE: the author's own filter and every such condition must all hold. One
     * that is already there, to the letter, is not written again - see {@link SqlBuild#isRequiredByWhere}.
     */
    void andWhere(String conditionSql) {
        if (whereConditions == null)
            whereConditions = new ArrayList<>();
        if (!whereConditions.contains(conditionSql))
            whereConditions.add(conditionSql);
    }

    /** Whether this very condition was ANDed onto the WHERE. The author's own filter is never looked at. */
    boolean hasWhereCondition(String conditionSql) {
        return whereConditions != null && whereConditions.contains(conditionSql);
    }

    /**
     * The WHERE as SQL; null or empty when there is none.
     *
     * <p>With nothing ANDed on, it is the author's filter exactly as compiled - so a statement no scope
     * applies to renders as it always has. With conditions, EVERY side is parenthesised, the author's
     * included. SQL binds {@code and} tighter than {@code or}, so:
     * <ul>
     *   <li>a filter with a top-level {@code or}, followed by a bare {@code and (scope)}, reads as
     *       {@code A or (B and scope)}: the scope constrains the last disjunct only, and
     *       {@code where <anything> or <anything>} reads the whole table - and it is the side an attacker
     *       writes (History: H-10);</li>
     *   <li>a condition with a top-level {@code or}, appended bare, reads as {@code (<filter> and A) or B},
     *       which returns rows the author's own filter excluded.</li>
     * </ul>
     * Unconditional rather than "only when needed": a rule that grows a second arm later must not depend on
     * someone noticing that it now does.
     */
    CharSequence where() {
        StringBuilder own = texts.get(SqlClause.WHERE);
        if (whereConditions == null)
            return own;
        StringBuilder where = new StringBuilder();
        if (Strings.isNotEmpty(own))
            where.append('(').append(own).append(')');
        for (String condition : whereConditions) {
            if (where.length() > 0)
                where.append(" and ");
            where.append('(').append(condition).append(')');
        }
        return where;
    }

    private static boolean endsWith(StringBuilder sb, String s) {
        int sbLength = sb.length();
        int sLength = s.length();
        if (sLength == 0 || sbLength < sLength)
            return false;
        for (int i = 0; i < sLength; i++)
            if (sb.charAt(i + sbLength - sLength) != s.charAt(i))
                return false;
        return true;
    }
}
