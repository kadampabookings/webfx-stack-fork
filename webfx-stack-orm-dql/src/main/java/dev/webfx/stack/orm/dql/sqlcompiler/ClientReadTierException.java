package dev.webfx.stack.orm.dql.sqlcompiler;

/**
 * Thrown by {@link ClientReadTier#refuseIfUnreadable} when a caller's tier may not root a read at a class.
 *
 * <p>Extends {@link IllegalArgumentException} on purpose: a tier refusal is the same KIND of event as the
 * compiler's other client-facing refusals — an unknown field, a {@code this} outside a scope condition — and
 * it must travel the same way. The query interceptor already expects {@code parseAndCompileSelect} to raise on
 * a bad statement and turns that into a failed query future; a refusal that is one of those exceptions reaches
 * the client as an ordinary refused read, with no SQL having run, rather than as a server error.
 *
 * <p>The {@linkplain #getMessage() message} is the provider's reason, which is already a caller-facing string
 * (the read policies pin it as one). {@link #getDomainClassName()} carries the class that was refused, for the
 * server log — kept separate from the message so a log can name the root without the client being told which
 * class tripped the tier.
 *
 * @author Claude Code
 */
public final class ClientReadTierException extends IllegalArgumentException {

    private final String domainClassName;

    public ClientReadTierException(String reason, String domainClassName) {
        super(reason);
        this.domainClassName = domainClassName;
    }

    public String getDomainClassName() {
        return domainClassName;
    }
}
