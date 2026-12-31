package dev.webfx.stack.db.datasource;

/**
 * The connection details of the <b>restricted-read</b> database role: a second login to the same database,
 * as a role granted {@code SELECT} on a short list of columns and nothing else.
 *
 * <p>A query stamped restricted-read ({@code QueryArgument.isRestrictedRead()}) runs on a pool built from
 * these details or it does not run. There is no fallback to the main connection, and that is the point of
 * holding them apart from {@link LocalDataSource}: the main details can never be mistaken for these.
 *
 * <p>Registered by the application at boot from its own configuration, or never, in which case every
 * restricted-read query fails and the application must not hand out a restricted-read session.
 *
 * @author Claude Code
 */
public final class RestrictedReadConnection {

    private static volatile ConnectionDetails details;

    private RestrictedReadConnection() {}

    /**
     * @param connectionDetails the role's own login. Refused when it names no user: a details object with a
     *                          null user would make the driver fall back to its default, which is not the role.
     */
    public static void register(ConnectionDetails connectionDetails) {
        if (connectionDetails == null || connectionDetails.getUsername() == null
            || connectionDetails.getUsername().isBlank())
            throw new IllegalArgumentException("The restricted-read connection needs a user of its own");
        details = connectionDetails;
    }

    /** The registered details, or null when none were. */
    public static ConnectionDetails details() {
        return details;
    }

    public static boolean isRegistered() {
        return details != null;
    }
}
