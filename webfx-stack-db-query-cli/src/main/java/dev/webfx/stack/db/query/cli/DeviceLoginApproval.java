package dev.webfx.stack.db.query.cli;

import java.net.URI;

/**
 * Where the operator goes to approve a device login — composed here, never taken from the server's reply.
 *
 * <h3>A whole URL, always</h3>
 *
 * <p>This once printed the path alone and explained, correctly, that the back office is usually not the
 * host the run was pointed at — while naming that host's origin in the explanation. So it knew a candidate
 * and withheld it, and the operator retyped a URL they could have clicked. A wrong guess costs a 404; a
 * code expires in five minutes, which is the more expensive of the two, as it proved while this was being
 * tested.
 *
 * <h3>The front office answers this path, which is why printing nothing was not the safe option</h3>
 *
 * <p>{@code staging.kadampabookings.org/device-login} renders a "Coming Soon — this section is being
 * migrated" page. Not a 404, which would have read as "wrong host", but a page that reads as "this feature
 * does not exist yet" — about a feature that is working and waiting for a code at that very moment.
 *
 * <h3>Shared, because both front ends send somebody to it</h3>
 *
 * <p>The terminal prints the link and the window shows it. Deriving it twice would mean two answers to
 * "where is the back office", and the wrong one would be whichever the operator happened to be using.
 *
 * @author Claude Code
 */
public final class DeviceLoginApproval {

    /** The route the back office serves the approval form on. */
    public static final String PATH = "/device-login";

    private DeviceLoginApproval() {
    }

    /**
     * A link and, when it was derived rather than given, what to be careful about.
     *
     * @param url         the whole address, ready to open
     * @param explanation what a reader needs to know about where it came from, or null when it was given
     * @param derived     whether this was worked out here rather than supplied by the operator
     */
    public record Link(String url, String explanation, boolean derived) {
    }

    /**
     * Where to send the operator: what they said, or this tool's best reading of the run's own host.
     *
     * @param endpoint the server the run is talking to
     * @param override an origin the operator supplied, or null
     */
    public static Link of(ServerEndpoint endpoint, String override) {
        String given = origin(override);
        if (given != null)
            return new Link(given + PATH, null, false);
        String own = endpoint == null ? null : endpoint.httpOrigin();
        if (looksLikeBackOffice(own))
            return new Link(own + PATH, "That link is derived from the server this run is talking to.", true);
        String guess = backOfficeGuess(own);
        String explanation = "The approval page is a BACK-OFFICE route. " + own + PATH
            + " belongs to the front office and shows a placeholder page rather than the form, so do not be"
            + " misled by it."
            + (guess == null ? "" : " The link above is this tool's GUESS at the back office for that host.");
        return new Link((guess != null ? guess : own) + PATH, explanation, true);
    }

    /**
     * This deployment's likely back-office origin for a front-office one, or null when there is no sensible
     * guess.
     *
     * <p>Declines on localhost, bare IPs and single-label hosts: in development the back office is a port
     * rather than a subdomain, and a guess there would be wrong in a way that teaches nothing.
     */
    public static String backOfficeGuess(String httpOrigin) {
        try {
            if (httpOrigin == null || looksLikeBackOffice(httpOrigin))
                return null;
            URI uri = URI.create(httpOrigin);
            String host = uri.getHost();
            if (host == null || !host.contains(".") || host.matches("[0-9.]+"))
                return null;
            return uri.getScheme() + "://backoffice." + host + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Whether an origin looks like a back office, which decides how loudly a derived link is hedged.
     *
     * <p>A guess about a NAME, never about what the link does — the worst a wrong one costs is a page that
     * does not open. It exists so the common case, a run pointed at the back-office host itself, stops
     * being warned about a mismatch that is not there.
     */
    public static boolean looksLikeBackOffice(String origin) {
        String host = origin == null ? "" : origin.toLowerCase();
        return host.contains("backoffice") || host.contains("back-office") || host.contains("//bo.");
    }

    /**
     * An operator-supplied origin, checked before it is shown as something to follow.
     *
     * <p>Null in, null out. The value is the operator's own, so this guards against a typo dressed up as a
     * destination rather than against an attacker — the same reason the URL is never taken from the
     * server's reply.
     *
     * <p>A path, query or fragment is refused rather than trimmed: an origin ending in {@code /device-login}
     * would otherwise produce {@code .../device-login/device-login}, and silently repairing it would teach
     * the option a shape it does not have.
     *
     * @throws IllegalArgumentException if it is not an http(s) origin
     */
    public static String origin(String raw) {
        if (raw == null || raw.isBlank())
            return null;
        String text = raw.trim();
        URI uri;
        try {
            uri = new URI(text);
        } catch (Exception e) {
            throw new IllegalArgumentException("The approval origin is not a URL: " + text);
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https")))
            throw new IllegalArgumentException(
                "The approval origin must start with http:// or https://, and this does not: " + text);
        if (uri.getHost() == null || uri.getHost().isBlank())
            throw new IllegalArgumentException("The approval origin names no host: " + text);
        if (uri.getQuery() != null || uri.getFragment() != null || uri.getUserInfo() != null)
            throw new IllegalArgumentException(
                "The approval origin is an origin, not a link - drop the query, fragment or credentials: "
                + text);
        String path = uri.getPath();
        if (path != null && !path.isEmpty() && !path.equals("/"))
            throw new IllegalArgumentException(
                "The approval origin is an origin, not a page - " + PATH + " is added to it: " + text);
        return text.endsWith("/") ? text.substring(0, text.length() - 1) : text;
    }
}
