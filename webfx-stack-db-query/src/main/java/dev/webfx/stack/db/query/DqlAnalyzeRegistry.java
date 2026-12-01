package dev.webfx.stack.db.query;

import java.util.HashMap;
import java.util.Map;

/**
 * Arms a DQL statement so that the next run of it <b>by this same client process</b> is captured, and hands
 * the plan back exactly once.
 *
 * <h3>Why not {@link SqlAnalyzeRegistry}</h3>
 *
 * <p>That one is armed with the exact SQL, which is the one thing this cannot know in advance: the SQL a
 * DQL statement becomes differs per caller, because the read scope is compiled into it — and that
 * difference is the whole subject. So the arm is on the DQL, and the capture records the SQL the server
 * actually produced.
 *
 * <h3>Why the run id is part of the key, and not "the caller"</h3>
 *
 * <p>Because {@link #claimIfArmed} disarms atomically, so exactly one execution captures an arm. Armed by
 * DQL alone, <b>the first occurrence by anybody wins</b>: a real member running the same statement in
 * production would be captured instead, and the operator would be shown a plan that is not the one they
 * asked for, with nothing on screen saying so. For a tool whose purpose is that the answer and the identity
 * agree, that is not an acceptable failure.
 *
 * <p>The run id works because the tool arms as one caller and runs as another <b>from one process on one
 * connection</b>, so it is the same for both, while a stranger's occurrence carries a different one. It
 * also settles the signed-out case, which "the caller" leaves ambiguous: an anonymous run has no user id
 * and still has a run id.
 *
 * <p><b>It is a correlation key, not an identity.</b> The client chooses it and nothing authenticates it.
 * That is sufficient here only because the plan is delivered to the administrator who armed it and never to
 * the caller under test — so the worst a forged run id can do is capture a plan that its own process then
 * cannot read, since reading is gated separately.
 *
 * <h3>Deliver once, then forget</h3>
 *
 * <p>{@link #takeResult} removes what it returns, and a claim removes the arm. Between them nothing is left
 * armed to catch a later occurrence, and nothing is left lying in a registry for a snapshot to ship — this
 * class is deliberately absent from the /monitor payload, unlike its neighbour. An arm whose run never
 * happens expires on its own.
 *
 * @author Claude Code
 */
public final class DqlAnalyzeRegistry {

    /** How long an arm waits for its run before it is forgotten. */
    public static final long ARM_TTL_MILLIS = 60_000;

    /** A cap, so a client that arms repeatedly and never reads cannot grow this without bound. */
    private static final int MAX_ENTRIES = 50;

    private static final DqlAnalyzeRegistry INSTANCE = new DqlAnalyzeRegistry();

    public static DqlAnalyzeRegistry get() {
        return INSTANCE;
    }

    /** What a statement's plan is captured under: the DQL, and the run that asked for it. */
    private record Key(String dql, String runId) {
    }

    private final Map<Key, Long> armedAt = new HashMap<>();
    private final Map<Key, Result> results = new HashMap<>();

    /**
     * Whether anything at all is armed — read on the query hot path, so it must stay this cheap.
     *
     * <p>Not synchronized on purpose: a stale false costs one missed capture, which the operator sees as
     * "nothing was captured" and retries, while synchronizing here would put a lock on every query the
     * server runs.
     */
    private volatile boolean anyArmed;

    private DqlAnalyzeRegistry() {
    }

    public boolean hasArmed() {
        return anyArmed;
    }

    /** Arms {@code dql} for the next run of it by {@code runId}. Replaces any previous arm of the same pair. */
    public synchronized void arm(String dql, String runId, long nowMillis) {
        if (dql == null || runId == null)
            return;
        purge(nowMillis);
        if (armedAt.size() + results.size() >= MAX_ENTRIES)
            return;
        Key key = new Key(dql, runId);
        armedAt.put(key, nowMillis);
        results.remove(key);   // a fresh arm supersedes a plan nobody collected
        anyArmed = true;
    }

    /**
     * Whether this occurrence is the one an arm was waiting for — and if so, disarms, so that exactly one
     * execution captures it.
     */
    public synchronized boolean claimIfArmed(String dql, String runId, long nowMillis) {
        if (dql == null || runId == null)
            return false;
        purge(nowMillis);
        Key key = new Key(dql, runId);
        Long armed = armedAt.remove(key);
        if (armed == null)
            return false;
        results.put(key, Result.pending(dql, nowMillis));
        anyArmed = !armedAt.isEmpty();
        return true;
    }

    /** Records what the claimed occurrence became. */
    public synchronized void storeResult(String dql, String runId, String sql, String parametersDisplay,
                                         String planText, String caller, long nowMillis) {
        Key key = new Key(dql, runId);
        if (results.containsKey(key))   // only for a claim that is still waiting; a fresh arm cancels it
            results.put(key, Result.ready(dql, sql, parametersDisplay, planText, caller, nowMillis));
    }

    /**
     * The plan for this pair, <b>removed as it is returned</b>, or null when there is none.
     *
     * <p>A PENDING result is returned without being removed: the run has been claimed and the plan is on its
     * way, so the reader is told to come back rather than told there is nothing.
     */
    public synchronized Result takeResult(String dql, String runId, long nowMillis) {
        purge(nowMillis);
        Key key = new Key(dql, runId);
        Result result = results.get(key);
        if (result != null && result.ready())
            results.remove(key);
        return result;
    }

    /** Forgets an arm and anything captured for it — for a tool giving up on an analysis it started. */
    public synchronized void forget(String dql, String runId) {
        Key key = new Key(dql, runId);
        armedAt.remove(key);
        results.remove(key);
        anyArmed = !armedAt.isEmpty();
    }

    /** Whether anything is armed or held for this run — for the tool to say so. */
    public synchronized boolean isArmed(String dql, String runId) {
        return armedAt.containsKey(new Key(dql, runId));
    }

    private void purge(long nowMillis) {
        armedAt.entrySet().removeIf(e -> nowMillis - e.getValue() > ARM_TTL_MILLIS);
        results.entrySet().removeIf(e -> nowMillis - e.getValue().atMillis > ARM_TTL_MILLIS);
        anyArmed = !armedAt.isEmpty();
    }

    /** A capture: waiting for its plan, or carrying one. */
    public static final class Result {
        public final String dqlStatement;
        public final String sql;                // THE POINT: the SQL the server produced, scope included
        public final String parametersDisplay;  // a count, never the values — they are somebody's data
        public final String planText;
        public final String caller;             // who the server captured it for, in its own words
        public final long atMillis;
        private final boolean ready;

        private Result(String dqlStatement, String sql, String parametersDisplay, String planText,
                       String caller, long atMillis, boolean ready) {
            this.dqlStatement = dqlStatement;
            this.sql = sql;
            this.parametersDisplay = parametersDisplay;
            this.planText = planText;
            this.caller = caller;
            this.atMillis = atMillis;
            this.ready = ready;
        }

        static Result pending(String dql, long atMillis) {
            return new Result(dql, null, null, null, null, atMillis, false);
        }

        static Result ready(String dql, String sql, String parametersDisplay, String planText, String caller,
                            long atMillis) {
            return new Result(dql, sql, parametersDisplay, planText, caller, atMillis, true);
        }

        public boolean ready() {
            return ready;
        }
    }
}
