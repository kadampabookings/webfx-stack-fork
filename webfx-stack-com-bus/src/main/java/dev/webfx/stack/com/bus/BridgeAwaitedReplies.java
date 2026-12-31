package dev.webfx.stack.com.bus;

import java.util.Iterator;
import java.util.LinkedHashSet;

/**
 * The reply addresses one connection has been handed by the server and has not answered yet.
 *
 * <p>A server push is a call the server makes to the client, and the client's acknowledgement comes back
 * as an ordinary frame sent to the reply address that call carried. A connection the bridge confines to
 * bus calls must still be allowed that one frame, or every push to it waits for an answer the bridge
 * dropped: found on staging on 31 December 2026, where signing a restricted-read session out never
 * answered, because the logout pushes the signed-out state and waits for the client to acknowledge it.
 *
 * <p>Kept per connection and consumed on use, so the exemption is exactly "the answer the server asked this
 * connection for, once" and never "any address that looks like a reply address": those are sequence
 * numbers, and another caller's pending request sits on the next one.
 *
 * <p>Bounded. A client that never answers its pushes must not grow this without limit; past the bound the
 * oldest address is forgotten, and a very late answer to it is refused, which is the safe direction.
 *
 * @author Claude Code
 */
public final class BridgeAwaitedReplies {

    static final int MAX_AWAITED = 64;

    private final LinkedHashSet<String> addresses = new LinkedHashSet<>();

    /** The server sent this connection a message that asks for an answer at this address. */
    public synchronized void asked(String replyAddress) {
        if (replyAddress == null || replyAddress.isEmpty())
            return;
        addresses.add(replyAddress);
        if (addresses.size() > MAX_AWAITED) {
            Iterator<String> oldest = addresses.iterator();
            oldest.next();
            oldest.remove();
        }
    }

    /** Whether this address is an answer the server is waiting for from this connection. Consumed: once. */
    public synchronized boolean answers(String address) {
        return address != null && addresses.remove(address);
    }
}
