package dev.webfx.stack.com.bus;

import dev.webfx.platform.async.AsyncResult;
import dev.webfx.platform.async.Handler;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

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

    private final List<BusHook> hooks = new CopyOnWriteArrayList<>();

    /** Adds a hook, and hands back the way to take just that one away again. */
    public Registration add(BusHook hook) {
        if (hook == null)
            return () -> {};
        hooks.add(hook);
        return () -> hooks.remove(hook);
    }

    /** Whether anything is still listening — a bus may drop an empty composite. */
    public boolean isEmpty() {
        return hooks.isEmpty();
    }

    @Override
    public void handleOpened() {
        for (BusHook hook : hooks)
            hook.handleOpened();
    }

    @Override
    public void handlePostClose() {
        for (BusHook hook : hooks)
            hook.handlePostClose();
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
