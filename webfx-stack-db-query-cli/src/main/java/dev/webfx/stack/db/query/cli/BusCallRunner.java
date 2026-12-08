package dev.webfx.stack.db.query.cli;

import dev.webfx.platform.ast.ReadOnlyAstArray;
import dev.webfx.platform.ast.ReadOnlyAstObject;
import dev.webfx.platform.async.Batch;
import dev.webfx.stack.com.bus.call.BusCallService;
import dev.webfx.stack.db.query.QueryResult;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Calls one bus endpoint as the current caller and hands back what came back as PLAIN Java: maps, lists and
 * scalars.
 *
 * <p><b>Why plain.</b> Whatever judges a reply — an application's catalogue of endpoint expectations — should
 * not have to name the platform's AST or query-result types to do it, so the conversion happens here, once,
 * in the module that already depends on both. An AST object becomes a {@link LinkedHashMap} (key order kept),
 * an AST array or a Java array a {@link List}, a {@link Batch} a list of its elements, and a
 * {@link QueryResult} a map of {@code columns} (null when the server sent no names), {@code rowCount},
 * {@code rows} and, when present, {@code entityMapping}.
 *
 * <p><b>A refusal is an outcome, not an exception.</b> Whether the server refused is usually the very thing
 * being asked, so {@link Outcome#refusal()} carries the server's own sentence and {@link Outcome#reply()} is
 * null. A call that never came back still throws, from {@link ClientRuntime#await}: that is a failed run, not
 * an answer.
 *
 * <p>Nothing here decides which addresses may be called. The application does, and must: an arbitrary
 * address is an arbitrary operation, writes included.
 *
 * @author Claude Code
 */
public final class BusCallRunner {

    private final long timeoutMillis;

    public BusCallRunner(long timeoutMillis) {
        this.timeoutMillis = timeoutMillis;
    }

    /** What one call answered: a plain reply, or the server's refusal sentence. */
    public record Outcome(Object reply, String refusal) {
        public boolean refused() {
            return refusal != null;
        }
    }

    public Outcome call(String address, Object argument) {
        try {
            Object reply = ClientRuntime.await(BusCallService.call(address, argument), timeoutMillis,
                                               "The call to " + address);
            return new Outcome(toPlain(reply), null);
        } catch (ClientRuntime.BusCallFailure e) {
            Throwable cause = e.getCause();
            String reason = cause == null ? null : cause.getMessage();
            return new Outcome(null, reason == null ? "(no reason given)" : reason);
        }
    }

    /** The plain form of a reply value. Public so a check can pin the conversion without a server. */
    public static Object toPlain(Object value) {
        if (value instanceof ReadOnlyAstObject object) {
            Map<String, Object> map = new LinkedHashMap<>();
            ReadOnlyAstArray keys = object.keys();
            for (int i = 0; i < keys.size(); i++) {
                String key = String.valueOf((Object) keys.getElement(i));
                map.put(key, toPlain(object.get(key)));
            }
            return map;
        }
        if (value instanceof ReadOnlyAstArray array) {
            List<Object> list = new ArrayList<>();
            for (int i = 0; i < array.size(); i++)
                list.add(toPlain(array.getElement(i)));
            return list;
        }
        if (value instanceof Batch<?> batch)
            return toPlain(batch.getArray());
        if (value instanceof Object[] array) {
            List<Object> list = new ArrayList<>();
            for (Object element : array)
                list.add(toPlain(element));
            return list;
        }
        if (value instanceof QueryResult result) {
            Map<String, Object> map = new LinkedHashMap<>();
            String[] names = result.getColumnNames();
            map.put("columns", names == null ? null : new ArrayList<>(Arrays.asList(names)));
            map.put("rowCount", result.getRowCount());
            List<Object> rows = new ArrayList<>();
            for (int row = 0; row < result.getRowCount(); row++) {
                List<Object> cells = new ArrayList<>();
                for (int column = 0; column < result.getColumnCount(); column++)
                    cells.add(toPlain(result.getValue(row, column)));
                rows.add(cells);
            }
            map.put("rows", rows);
            // The metadata a "with metadata" query carries, which is where the selected fields are named
            // when the column names are not: a check on what a reply DISCLOSES must be able to read it.
            if (result.getEntityMapping() != null)
                map.put("entityMapping", toPlain(result.getEntityMapping()));
            return map;
        }
        return value;
    }
}
