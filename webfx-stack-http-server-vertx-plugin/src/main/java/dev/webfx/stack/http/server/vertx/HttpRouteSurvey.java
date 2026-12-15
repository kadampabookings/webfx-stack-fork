package dev.webfx.stack.http.server.vertx;

import dev.webfx.platform.util.vertx.VertxInstance;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Route;
import io.vertx.ext.web.Router;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What this server's HTTP router holds, and which of it a request WOULD reach — read from the live router,
 * without sending anything through it.
 *
 * <h3>Why it reads and never dispatches</h3>
 *
 * <p>The obvious probe is a request: send {@code OPTIONS}, or a method of our own, and see what answers.
 * On this server that runs what it asks about. Most routes here are registered for ANY method, the payment
 * callbacks and the image writes among them, so a probing request is the call itself; and the legacy proxy
 * forwards whatever arrives to another host. Nothing below touches a handler: it reads
 * {@link Router#getRoutes()} and decides, from each route's own declaration, whether a method and a path
 * fall under it.
 *
 * <h3>What the answer is, and is not</h3>
 *
 * <p>It is the ordered list of routes a request would be OFFERED to. Whether a route answers or passes the
 * request on is up to its handler, which this cannot see; the role each of this module's own routes carries
 * ({@link #ROLE}) says which it is, and for everybody else's the reader needs the route catalogue. It is
 * NOT an authorisation: no HTTP route here shares a gate, each handler decides for itself who is asking,
 * and none of that is visible from the router.
 *
 * <h3>Matching is Vert.x's rule, rewritten, and held to it by a check</h3>
 *
 * <p>Vert.x exposes a route's path, its methods and whether it is exact, but not the decision itself, which
 * lives in {@code RouteState.matches} behind a routing context only a real request can build. So the rule is
 * restated here from that source (5.2.4), and {@code scripts/checks/http-router} runs both against the same
 * routes over a real socket and fails on any request they disagree about. Two things Vert.x does that this
 * does not: it normalises the path first, so a path that normalisation would change is refused rather than
 * answered about ({@link #plainPathProblem}); and it honours {@code consumes}/{@code produces}, which no
 * route on this server declares.
 *
 * @author Claude Code
 */
public final class HttpRouteSurvey {

    /** Metadata key: what one of this module's own routes is for. Set where the route is registered. */
    static final String ROLE = "webfx.role";

    /** Metadata key: the virtual-host pattern a route was restricted to, which Vert.x does not give back. */
    static final String VIRTUAL_HOST = "webfx.virtualHost";

    private HttpRouteSurvey() {
    }

    // Package-private, both of them: the door is held by the two endpoints, so anything else in this process
    // that could call these would be reading the table without passing it.

    /** The live router's routes, in the order a request meets them. */
    static List<Map<String, Object>> routes() {
        return describe(liveRoutes());
    }

    /** What a request of this method, path, host and Accept header would be offered to, on the live router. */
    static Map<String, Object> match(String method, String path, String host, String accept) {
        return match(liveRoutes(), method, path, host, accept);
    }

    private static List<Route> liveRoutes() {
        Router router = VertxInstance.getHttpRouter();
        return router == null ? List.of() : router.getRoutes();
    }

    // ─── Describing ────────────────────────────────────────────────────────

    static List<Map<String, Object>> describe(List<Route> routes) {
        List<Map<String, Object>> described = new ArrayList<>();
        for (int i = 0; i < routes.size(); i++)
            described.add(describe(i, routes.get(i)));
        return described;
    }

    private static Map<String, Object> describe(int index, Route route) {
        Map<String, Object> description = new LinkedHashMap<>();
        description.put("index", index);
        description.put("shape", shape(route));
        String path = route.getPath();
        if (path != null)
            description.put("path", route.isExactPath() ? path : path + "*");
        else if (route.isRegexPath())
            description.put("regex", route.getName());
        description.put("methods", methodNames(route));
        String role = route.getMetadata(ROLE);
        if (role != null)
            description.put("role", role);
        String virtualHost = route.getMetadata(VIRTUAL_HOST);
        if (virtualHost != null)
            description.put("virtualHost", virtualHost);
        if (route.getSubRouter() != null)
            description.put("subRouter", Boolean.TRUE);
        return description;
    }

    /** all | exact | prefix | params | regex — which of Vert.x's four ways of matching a path this route uses. */
    private static String shape(Route route) {
        String path = route.getPath();
        if (path == null)
            return route.isRegexPath() ? "regex" : "all";
        if (path.indexOf(':') >= 0)
            return "params";
        return route.isExactPath() ? "exact" : "prefix";
    }

    /** The methods a route is restricted to, sorted; empty means any, which is how most are registered here. */
    private static List<String> methodNames(Route route) {
        Set<String> names = new TreeSet<>();
        Set<HttpMethod> methods = route.methods();
        if (methods != null)
            for (HttpMethod method : methods)
                names.add(method.name());
        return new ArrayList<>(names);
    }

    // ─── Matching ──────────────────────────────────────────────────────────

    static final String OFFERED = "offered";
    static final String METHOD_NOT_ALLOWED = "method not allowed";
    static final String HOST_NOT_GIVEN = "depends on the host";

    static Map<String, Object> match(List<Route> routes, String method, String path, String host, String accept) {
        Map<String, Object> answer = new LinkedHashMap<>();
        String problem = requestProblem(method, path, host, accept);
        if (problem != null) {
            answer.put("refused", problem);
            return answer;
        }
        String upperMethod = method.trim().toUpperCase(Locale.ROOT);
        answer.put("method", upperMethod);
        answer.put("path", path);
        List<Map<String, Object>> offered = new ArrayList<>();
        // Vert.x's own bookkeeping (RoutingContextImplBase): every route a request is offered to puts the
        // pending failure back to 404, and a route that matches the path but not the method raises it to 405.
        // So what is left when nothing answers is 405 only if such a route comes AFTER the last one offered.
        boolean methodRefusedSinceLastOffer = false;
        for (int i = 0; i < routes.size(); i++) {
            Route route = routes.get(i);
            // A route holding only a failure handler is never offered a request that has not failed.
            if (VertxHttpRouterConfigurator.ROLE_FAILURE_ONLY.equals(route.getMetadata(ROLE)))
                continue;
            String verdict = verdict(route, upperMethod, path, host);
            if (verdict == null)
                continue;
            if (METHOD_NOT_ALLOWED.equals(verdict)) {
                methodRefusedSinceLastOffer = true;
                continue;
            }
            if (OFFERED.equals(verdict))
                methodRefusedSinceLastOffer = false;
            Map<String, Object> entry = describe(i, route);
            entry.put("verdict", verdict);
            if (VertxHttpRouterConfigurator.ROLE_SPA_FALLBACK.equals(route.getMetadata(ROLE)))
                entry.put("servesTheShell", VertxHttpRouterConfigurator.wantsThePage(path, accept));
            offered.add(entry);
        }
        answer.put("offeredTo", offered);
        answer.put("ifNothingAnswers", methodRefusedSinceLastOffer ? 405 : 404);
        return answer;
    }

    private static final Pattern METHOD = Pattern.compile("[A-Za-z-]{1,32}");

    /**
     * Why a request cannot be answered about, or null when it can — every word checked before any is used.
     *
     * <p>The method must be a token, because a route restricted to some methods turns it into an
     * {@code HttpMethod}, which throws on anything else: the same bad method was answered for one path and
     * failed the call for another, depending on which routes the path happened to reach. The host is matched
     * against configured virtual-host patterns, whose wildcards make that match slower than linear, so it
     * gets the length a host name can have and no more.
     */
    static String requestProblem(String method, String path, String host, String accept) {
        if (method == null || method.isBlank())
            return "no method given";
        if (!METHOD.matcher(method.trim()).matches())
            return "the method is not an HTTP method name";
        String pathProblem = plainPathProblem(path);
        if (pathProblem != null)
            return pathProblem;
        if (host != null && host.length() > 255)
            return "the host is too long";
        if (accept != null && accept.length() > 1024)
            return "the Accept header is too long";
        return null;
    }

    /**
     * Why a path cannot be answered about, or null when it can.
     *
     * <p>Vert.x matches the NORMALISED path: dot segments resolved, doubled slashes collapsed, some escapes
     * decoded. Restating that too would be a second rule to keep in step, for inputs nobody needs a probe to
     * be right about — so a path normalisation could change is refused, which is an answer the caller can
     * see, rather than answered about as though it were the path the router will meet.
     */
    static String plainPathProblem(String path) {
        if (path == null || path.isEmpty() || path.charAt(0) != '/')
            return "the path must start with '/'";
        if (path.length() > 2048)
            return "the path is too long";
        if (path.indexOf('?') >= 0 || path.indexOf('#') >= 0)
            return "give the path alone, without a query or a fragment";
        if (path.indexOf('%') >= 0 || path.indexOf('\\') >= 0 || path.contains("//")
            || path.contains("/./") || path.contains("/../") || path.endsWith("/.") || path.endsWith("/.."))
            return "the path would be changed by normalisation, and this answers only for a path taken as written";
        for (int i = 0; i < path.length(); i++) {
            char c = path.charAt(i);
            if (c <= ' ' || c >= 0x7f)
                return "the path holds a character that would be escaped in a request";
        }
        return null;
    }

    /** {@link #OFFERED}, {@link #HOST_NOT_GIVEN}, {@link #METHOD_NOT_ALLOWED}, or null when the route is not reached. */
    static String verdict(Route route, String upperMethod, String path, String host) {
        if (!pathMatches(route, path))
            return null;
        Set<HttpMethod> methods = route.methods();
        if (methods != null && !methods.isEmpty() && !methods.contains(HttpMethod.valueOf(upperMethod)))
            return METHOD_NOT_ALLOWED;
        String virtualHost = route.getMetadata(VIRTUAL_HOST);
        if (virtualHost == null)
            return OFFERED;
        if (host == null || host.isBlank())
            return HOST_NOT_GIVEN;
        return virtualHostPattern(virtualHost).matcher(hostWithoutPort(host)).matches() ? OFFERED : null;
    }

    static boolean pathMatches(Route route, String requestPath) {
        String path = route.getPath();
        if (path == null) // a regex route, or one registered for every path
            return !route.isRegexPath() || Pattern.compile(route.getName()).matcher(requestPath).matches();
        boolean exact = route.isExactPath();
        if (path.indexOf(':') >= 0)
            return paramsPattern(path, exact).matcher(requestPath).matches();
        boolean pathEndsWithSlash = path.endsWith("/");
        if (exact)
            return pathMatchesExact(path, requestPath, pathEndsWithSlash);
        // A prefix route, "/x/*", holds "/x/" — and is also reached by "/x" itself, which is the case below.
        if (pathEndsWithSlash && requestPath.length() == path.length() - 1
            && path.regionMatches(0, requestPath, 0, path.length() - 1))
            return true;
        return requestPath.startsWith(path);
    }

    /** RouteState.pathMatchesExact: a trailing slash on the request is ignored unless the route's own ends in one. */
    private static boolean pathMatchesExact(String base, String other, boolean significantSlash) {
        int len = other.length();
        if (significantSlash) {
            if (other.charAt(len - 1) != '/')
                return false;
        } else if (other.charAt(len - 1) == '/') {
            len--;
            return base.length() == len && other.regionMatches(0, base, 0, len);
        }
        return other.equals(base);
    }

    private static final Pattern RE_OPERATORS_NO_STAR = Pattern.compile("([\\(\\)\\$\\+\\.])");
    private static final Pattern RE_TOKEN_SEARCH = Pattern.compile(":([A-Za-z0-9_]+)(?:::([A-Za-z0-9_]+))?");
    private static final Map<String, String> TYPE_PATTERNS = Map.of(
        "integer", "-?\\d+",
        "number", "-?\\d+(?:\\.\\d+)?",
        "boolean", "true|false",
        "uuid", "\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}");

    /**
     * RouteImpl.createPatternRegex, from what the route gives back: its path with the trailing {@code *}
     * already taken off, and whether it is exact.
     */
    static Pattern paramsPattern(String path, boolean exact) {
        String escaped = RE_OPERATORS_NO_STAR.matcher(path).replaceAll("\\\\$1");
        Matcher m = RE_TOKEN_SEARCH.matcher(escaped);
        StringBuilder regex = new StringBuilder();
        while (m.find()) {
            String typePattern = m.group(2) == null ? "[^/]+" : TYPE_PATTERNS.getOrDefault(m.group(2), "[^/]+");
            m.appendReplacement(regex, Matcher.quoteReplacement("(" + typePattern + ")"));
        }
        m.appendTail(regex);
        if (!exact)
            regex.append(".*");
        else if (!path.endsWith("/"))
            regex.append("/?");
        return Pattern.compile(regex.toString());
    }

    /** Route.virtualHost's own translation of a host pattern. */
    static Pattern virtualHostPattern(String hostnamePattern) {
        return Pattern.compile(hostnamePattern.replaceAll("\\.", "\\\\.").replaceAll("[*]", "(.*?)"),
            Pattern.CASE_INSENSITIVE);
    }

    private static String hostWithoutPort(String host) {
        String trimmed = host.trim();
        if (trimmed.length() > 3 && trimmed.charAt(0) == '[') {
            int close = trimmed.indexOf(']');
            if (close != -1)
                return trimmed.substring(1, close);
        }
        int colon = trimmed.lastIndexOf(':');
        return colon == -1 ? trimmed : trimmed.substring(0, colon);
    }
}
