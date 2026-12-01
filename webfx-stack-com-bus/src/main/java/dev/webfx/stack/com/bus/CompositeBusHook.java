package dev.webfx.stack.com.bus;

import dev.webfx.platform.async.AsyncResult;
import dev.webfx.platform.async.Handler;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Several {@link BusHook}s behaving as one, so that a bus can carry more than a single interested party.
 *
 * <h3>Why this exists</h3>
 *
 * <p>{@link Bus#setHook} holds exactly one hook, and replaces silently. That was workable while nothing
 * outside the bus implementations used it, and it stopped being workable the moment the push client needed
 * to hear "the connection is open" too: whoever called {@code setHook} second would have removed the first
 * without any sign of it. A hook that can be lost is the same class of defect as a service interceptor that
 * forgets to delegate a method — nothing fails, something merely stops happening.
 *
 * <h3>How the two kinds of method combine</h3>
 *
 * <ul>
 *   <li><b>Notifications</b> ({@code handleOpened}, {@code handlePostClose}) go to every hook, in the order
 *       they were added. One that throws must not rob the others of the news, so each is called in its own
 *       try.</li>
 *   <li><b>Vetoes</b> ({@code handlePreClose}, {@code handlePreRegister}, {@code handleSendOrPub},
 *       {@code handleReceiveMessage}) pass only when EVERY hook allows it. Any other rule would let a
 *       second hook quietly overturn the refusal of the first, which is the opposite of what a veto is for.
 *       Every hook is asked even once one has refused, because these methods are also how a hook learns
 *       what was attempted.</li>
 * </ul>
 *
 * @author Claude Code
 */
public final class CompositeBusHook implements BusHook {

    /**
     * The hooks, replaced wholesale on every change rather than mutated in place, so that a hook removing
     * itself from inside {@link #handleOpened} cannot disturb the loop that is walking them.
     *
     * <p><b>Not a {@code CopyOnWriteArrayList}</b>, which is what this wants and what it first used. GWT's
     * emulated JRE has no {@code java.util.concurrent}, so the legacy back office stopped compiling with
     * "No source code is available for type java.util.concurrent.CopyOnWriteArrayList" — and because the
     * GWT compile is not part of the ordinary deploy, the break waited silently for whoever next asked for
     * one. This was the only class in this module that reached outside the emulated JRE. Hence the
     * hand-rolled equivalent: {@code volatile} for the readers, {@code synchronized} for the two writers.
     */
    private volatile List<BusHook> hooks = Collections.emptyList();

    /** Adds a hook, and hands back the way to take just that one away again. */
    public synchronized Registration add(BusHook hook) {
        if (hook == null)
            return Registration.EMPTY;
        List<BusHook> updated = new ArrayList<>(hooks);
        updated.add(hook);
        hooks = updated;
        return () -> remove(hook);
    }

    /** Takes one hook away, leaving whatever list the running loops are walking untouched. */
    private synchronized void remove(BusHook hook) {
        List<BusHook> updated = new ArrayList<>(hooks);
        if (updated.remove(hook))
            hooks = updated;
    }

    /** Whether anything is still listening — a bus may drop an empty composite. */
    public boolean isEmpty() {
        return hooks.isEmpty();
    }

    @Override
    public void handleOpened() {
        notifyAll(BusHook::handleOpened);
    }

    @Override
    public void handlePostClose() {
        notifyAll(BusHook::handlePostClose);
    }

    /**
     * Gives every hook the news, then rethrows the first failure if there was one.
     *
     * <p>Both halves matter. Calling each in its own try is what stops one broken hook robbing the rest —
     * the reason this class exists is that a lost hook is a silent defect, and a hook that is present but
     * never reached is the same defect wearing a different hat. Rethrowing afterwards is what stops the
     * cure being worse: a swallowed exception here would mean a hook could fail on every connection for
     * the life of the process with nothing anywhere to say so.
     *
     * <p>The first failure is the one rethrown, not the last, because it is the one with the cause that
     * has not yet been influenced by a half-finished round.
     */
    private void notifyAll(Consumer<BusHook> notification) {
        RuntimeException first = null;
        for (BusHook hook : hooks) {
            try {
                notification.accept(hook);
            } catch (RuntimeException e) {
                if (first == null)
                    first = e;
            }
        }
        if (first != null)
            throw first;
    }

    @Override
    public boolean handlePreClose() {
        boolean allow = true;
        for (BusHook hook : hooks)
            allow &= hook.handlePreClose();   // every hook is asked, and one "no" is the answer
        return allow;
    }

    @Override
    public boolean handlePreRegister(String address, Handler<? extends Message> handler) {
        boolean allow = true;
        for (BusHook hook : hooks)
            allow &= hook.handlePreRegister(address, handler);
        return allow;
    }

    @Override
    public boolean handleReceiveMessage(Message<?> message) {
        boolean allow = true;
        for (BusHook hook : hooks)
            allow &= hook.handleReceiveMessage(message);
        return allow;
    }

    @Override
    public <T> boolean handleSendOrPub(boolean send, String address, Object msg, DeliveryOptions options,
                                       Handler<AsyncResult<Message<T>>> replyHandler) {
        boolean allow = true;
        for (BusHook hook : hooks)
            allow &= hook.handleSendOrPub(send, address, msg, options, replyHandler);
        return allow;
    }

    @Override
    public boolean handleUnregister(String address) {
        boolean allow = true;
        for (BusHook hook : hooks)
            allow &= hook.handleUnregister(address);
        return allow;
    }
}
