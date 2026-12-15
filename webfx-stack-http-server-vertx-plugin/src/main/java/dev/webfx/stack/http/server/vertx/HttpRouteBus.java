package dev.webfx.stack.http.server.vertx;

import dev.webfx.platform.ast.AST;
import dev.webfx.platform.ast.AstArray;
import dev.webfx.platform.ast.AstObject;

import dev.webfx.platform.ast.ReadOnlyAstArray;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * What the two HTTP route endpoints share: their addresses, what they say about themselves, and the reply
 * shape.
 *
 * <p>The replies are untagged AST objects built from {@link HttpRouteSurvey}'s plain maps, so they need no
 * codec of an application's on either side — the same choice {@code service/buscall/probeEntryGuard} made.
 *
 * @author Claude Code
 */
final class HttpRouteBus {

    static final String LIST_ADDRESS = "service/http/listRoutes";
    static final String PROBE_ADDRESS = "service/http/probeRoute";

    /** Sent in every reply, so that no client has to remember what the answer does not cover. */
    static final String SCOPE =
        "Read from the live router; no request was sent and no handler ran. It says which routes a request"
        + " would be offered to, in order - not whether a handler would accept the caller: each HTTP route"
        + " decides that for itself, and the route catalogue is where that is declared.";

    private HttpRouteBus() {
    }

    static AstObject reply(String key, Object value) {
        AstObject reply = AST.createObject();
        reply.set("scope", SCOPE);
        reply.set(key, toAst(value));
        return reply;
    }

    private static Object toAst(Object value) {
        if (value instanceof Map<?, ?> map) {
            AstObject object = AST.createObject();
            for (Map.Entry<?, ?> e : map.entrySet())
                object.set(String.valueOf(e.getKey()), toAst(e.getValue()));
            return object;
        }
        if (value instanceof Collection<?> collection) {
            AstArray array = AST.createArray();
            for (Object element : collection)
                array.push(toAst(element));
            return array;
        }
        return value; // strings, booleans and numbers go through as they are
    }

    /**
     * The probe's argument as words, however the bus delivered it: a Java array, an AST array (which is what
     * an array sent by a client arrives as), a list, or one string split on spaces ({@code "GET /health"}).
     *
     * <p>A lone string inside an array is split too, so a client that always wraps its argument in an array
     * can still send the one-string form. Anything else yields no words, and the survey then says which
     * word it is missing — rather than a stringified container being read as the method.
     */
    static String[] words(Object argument) {
        List<Object> parts;
        if (argument instanceof Object[] array)
            parts = Arrays.asList(array);
        else if (argument instanceof ReadOnlyAstArray ast) {
            parts = new ArrayList<>();
            for (int i = 0; i < ast.size(); i++)
                parts.add(ast.getElement(i));
        } else if (argument instanceof List<?> list)
            parts = new ArrayList<>(list);
        else if (argument instanceof String text)
            parts = Arrays.asList((Object[]) text.trim().split("\\s+"));
        else
            return new String[0];
        if (parts.size() == 1 && parts.get(0) instanceof String only)
            parts = Arrays.asList((Object[]) only.trim().split("\\s+"));
        String[] words = new String[parts.size()];
        for (int i = 0; i < words.length; i++)
            words[i] = parts.get(i) instanceof String word ? word : null; // a number or an object is no word
        return words;
    }

    static String word(String[] words, int index) {
        return index < words.length && words[index] != null && !words[index].isBlank() ? words[index].trim() : null;
    }
}
