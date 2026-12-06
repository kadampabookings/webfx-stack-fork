package dev.webfx.stack.orm.dql.sqlcompiler;

/**
 * Whether a client's tier may read a given entity AS A ROOT — the third read-authorization mechanism, beside
 * {@link ClientReadScope} (the row filter) and {@code DenyingCompilerDomainModelReader} (the absolute deny).
 *
 * <h3>Why it sits here, and not in a {@code CompilerDomainModelReader}</h3>
 *
 * <p>A tier rule is ROOT-sensitive: an anonymous caller may root a read at {@code Document} and navigate it to
 * {@code person} (resume-payment does, and must keep working), but may not root a read AT {@code Person}. The
 * reader cannot draw that line — {@code getDomainClassSqlTableName} fires for the FROM entity, every join and
 * every common-table entity alike, with nothing to say which is which, so a tier check there would refuse
 * resume-payment the moment its {@code Document} read reached {@code money_transfer} through a join. The reader
 * is right for the deny list, which is absolute and context-free; it is wrong for the tier, which turns on
 * whether the class is the thing being SELECTED.
 *
 * <p>This seam fires at exactly the point the question needs: {@link ExpressionSqlCompiler} builds one select
 * at a time, from one place, so a check attached to the select's own domain class is asked once per root the
 * statement actually selects — the main select, each CTE body, each branch of a union, and every subquery —
 * and never for a table reached only by a navigation join. It is the same reach {@link ClientReadScope} gets
 * from the same place, for the same structural reason: a pass over the parsed statement would be only as
 * complete as its author's memory of the grammar, and the grammar is why this was needed —
 * {@code with l as (select id from Letter) select … from Event} named a back-office class in a statement a
 * caller with no session ran, because the gate that reads the shape takes only the main select's root.
 *
 * <h3>Why it THROWS, where {@link ClientReadScope} returns a condition</h3>
 *
 * <p>A scope narrows a read to some rows; a tier refusal is all-or-nothing — there is no row predicate that
 * means "you may not read this class at all". So the provider returns a reason rather than an expression, and
 * a reason abandons the compile. Abandoning it is the whole safety of it: no {@link dev.webfx.stack.orm.dql.sqlcompiler.sql.SqlCompiled}
 * is produced, so no SQL reaches the database, and the failure joins the path a syntax error already takes —
 * the one the query interceptor notes "may raise an exception on syntax error or unknown fields" — surfacing
 * as a failed query future, not a disclosure. Fail-closed is the direction a broken authorization check must
 * fail in, and here it is the only direction it can.
 *
 * <h3>The token is opaque, exactly as it is to {@link ClientReadScope}</h3>
 *
 * <p>DQL has no notion of a tier, so the seam is handed the same per-caller token the scope rides on
 * (member / guest / anonymous / …) and asks the provider what that tier may root. Keeping the vocabulary on
 * the far side keeps the dependency pointing one way, and lets the compilation cache stay correct for the same
 * reason it does for scope: compiled SQL is keyed by statement text joined with the token, so a statement a
 * guest may not run and a member may is never served from one entry.
 *
 * @author Claude Code
 */
public final class ClientReadTier {

    public interface Provider {
        /**
         * The reason this tier may not root a read at {@code domainClass}, or null to allow it.
         *
         * <p>Asked once per select the compiler builds, so it must be cheap and must depend on nothing but its
         * two arguments — the class being selected and the opaque tier token. It is NOT asked for a class
         * reached by a navigation join; that is deliberate (see the class javadoc) and is what lets a rooted
         * read navigate to a class its tier could not itself root.
         */
        String refusalReason(Object domainClass, Object scopeToken);

        /**
         * The reason this tier may not read {@code domainClass} as a COMMA-JOIN additional-FROM entity
         * ({@code from A a, B b}), or null to allow it. Default null: a provider that does not override this
         * adds no additional-FROM protection.
         *
         * <p>Stricter than {@link #refusalReason} on purpose, because the question is different. A SELECTED
         * root is reached by the row scope ({@link ClientReadScope}) and by root-level policies; a comma-joined
         * additional-FROM entity is reached by <b>neither</b> — the compiler registers it as a bare table and
         * injects no scope condition for it, and no policy keyed on the statement's root ever sees it. So a
         * class that is safe as a root only because something ELSE governs it — a {@code reviewed} class whose
         * own read rule narrows it, a scoped class — is NOT safe here: comma-joined, it would be read in full.
         * Only a freely public class, which needs no governance, is. This is the hole that let
         * {@code select p.email from Event e, Person p} read every person unscoped.
         */
        default String additionalFromRefusalReason(Object domainClass, Object scopeToken) {
            return null;
        }
    }

    /**
     * Volatile for the reason {@link ClientReadScope}'s is: {@link #refuseIfUnreadable} asks nothing when this
     * is null, so a thread that cannot yet see the boot-time registration compiles the read WITHOUT the tier
     * check rather than with a half-built one. That is the same fail-OPEN a missing scope provider has, and it
     * is tolerable for the same narrow reason — registration happens once at boot, before the first client
     * read — and no wider: this seam is the exhaustive backstop, while the per-caller read policies enforce the
     * ordinary rooted case without depending on it.
     */
    private static volatile Provider provider;

    public static void registerProvider(Provider provider) {
        ClientReadTier.provider = provider;
    }

    /**
     * Throws {@link ClientReadTierException} if a provider is registered, a token is present, and the provider
     * refuses this class as a root. A no-op otherwise — with no provider or no token the compile is byte-for-byte
     * what it was, which is every statement the system sends today.
     *
     * <p>The caller guards this with {@code isCompilingScopeCondition()}, exactly as it guards the scope
     * injection: a condition the server itself authored is not a client read, and its own sub-selects must not
     * be tier-checked.
     */
    public static void refuseIfUnreadable(Object domainClass, Object scopeToken) {
        if (provider == null || scopeToken == null)
            return;
        String reason = provider.refusalReason(domainClass, scopeToken);
        if (reason != null)
            throw new ClientReadTierException(reason, String.valueOf(domainClass));
    }

    /**
     * Like {@link #refuseIfUnreadable}, but for a comma-join additional-FROM entity — which escapes the row
     * scope as well as the root tier, so the provider applies the stricter {@link Provider#additionalFromRefusalReason}.
     * A no-op with no provider or no token (a server-origin read carries no token, so its comma-joins, if any,
     * are untouched).
     */
    public static void refuseIfUnreadableAsAdditionalFrom(Object domainClass, Object scopeToken) {
        if (provider == null || scopeToken == null)
            return;
        String reason = provider.additionalFromRefusalReason(domainClass, scopeToken);
        if (reason != null)
            throw new ClientReadTierException(reason, String.valueOf(domainClass));
    }
}
