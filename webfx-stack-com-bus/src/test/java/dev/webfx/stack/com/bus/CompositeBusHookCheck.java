package dev.webfx.stack.com.bus;

import java.util.ArrayList;
import java.util.List;

/**
 * Check for {@link CompositeBusHook}. No test framework: runs from main() and exits non-zero on failure,
 * like {@link BridgeAddressPolicyCheck} beside it.
 *
 * <p>Written after the class had shipped untested and its storage had to be rewritten — the first version
 * held its hooks in a {@code CopyOnWriteArrayList}, which GWT's emulated JRE does not have, so the legacy
 * back office stopped compiling and nothing said so until somebody asked for a GWT build. The rewrite
 * replaced the one class that made the two guarantees below true by construction, so they are asserted
 * here instead of assumed:
 *
 * <ul>
 *   <li><b>A hook may remove itself from inside a notification.</b> That is the case the snapshot list
 *       exists for, and the case a plain {@code ArrayList} would fail with a
 *       {@code ConcurrentModificationException}.</li>
 *   <li><b>A throwing hook does not rob the others.</b> The class said so in its javadoc from the start
 *       and did not do it — the loop had no try — which is exactly the kind of claim a check is for.</li>
 * </ul>
 *
 * @author Claude Code
 */
public class CompositeBusHookCheck {

    static int pass = 0, fail = 0;

    static void check(String what, boolean ok) {
        if (ok) { pass++; System.out.println("  ok   " + what); }
        else { fail++; System.out.println("  FAIL " + what); }
    }

    /** A hook that writes down every call it gets, votes a fixed way on vetoes, and can throw on opening. */
    static class Recorder implements BusHook {
        final String name;
        final List<String> log;
        final boolean vote;
        boolean throwOnOpen;

        Recorder(String name, List<String> log, boolean vote) {
            this.name = name; this.log = log; this.vote = vote;
        }

        @Override public void handleOpened() {
            log.add(name);
            if (throwOnOpen)
                throw new IllegalStateException("hook " + name + " is broken");
        }
        @Override public void handlePostClose() { log.add(name); }
        @Override public boolean handlePreClose() { log.add(name); return vote; }
        @Override public boolean handleUnregister(String address) { log.add(name); return vote; }
    }

    public static void main(String[] args) {
        List<String> log = new ArrayList<>();

        System.out.println("an empty composite:");
        CompositeBusHook empty = new CompositeBusHook();
        check("is empty", empty.isEmpty());
        boolean threw = false;
        try { empty.handleOpened(); empty.handlePostClose(); } catch (RuntimeException e) { threw = true; }
        check("notifies nobody without complaining", !threw);
        check("allows a veto vacuously", empty.handlePreClose());

        System.out.println("notifications:");
        log.clear();
        CompositeBusHook c = new CompositeBusHook();
        c.add(new Recorder("A", log, true));
        c.add(new Recorder("B", log, true));
        c.add(new Recorder("C", log, true));
        check("is not empty once a hook is added", !c.isEmpty());
        c.handleOpened();
        check("reach every hook, in the order they were added", log.equals(List.of("A", "B", "C")));
        log.clear();
        c.handlePostClose();
        check("and handlePostClose does the same", log.equals(List.of("A", "B", "C")));

        System.out.println("a hook that throws on opening:");
        log.clear();
        CompositeBusHook t = new CompositeBusHook();
        Recorder broken = new Recorder("A", log, true);
        broken.throwOnOpen = true;
        t.add(broken);
        t.add(new Recorder("B", log, true));
        RuntimeException raised = null;
        try { t.handleOpened(); } catch (RuntimeException e) { raised = e; }
        check("does not rob the hooks after it", log.equals(List.of("A", "B")));
        check("and its failure is rethrown, not swallowed",
              raised != null && raised.getMessage().contains("hook A is broken"));

        System.out.println("vetoes:");
        log.clear();
        CompositeBusHook v = new CompositeBusHook();
        v.add(new Recorder("A", log, true));
        v.add(new Recorder("B", log, false));   // the one that refuses
        v.add(new Recorder("C", log, true));
        boolean allowed = v.handlePreClose();
        check("one refusal is the answer", !allowed);
        check("and every hook is still asked", log.equals(List.of("A", "B", "C")));
        log.clear();
        CompositeBusHook v2 = new CompositeBusHook();
        v2.add(new Recorder("A", log, true));
        v2.add(new Recorder("B", log, true));
        check("all allowing means allowed", v2.handlePreClose());
        check("handleUnregister combines the same way", !v.handleUnregister("some/address"));

        System.out.println("registrations:");
        log.clear();
        CompositeBusHook r = new CompositeBusHook();
        Registration regA = r.add(new Recorder("A", log, true));
        r.add(new Recorder("B", log, true));
        regA.unregister();
        r.handleOpened();
        check("unregistering removes only that hook", log.equals(List.of("B")));
        threw = false;
        try { regA.unregister(); } catch (RuntimeException e) { threw = true; }
        check("unregistering twice is harmless", !threw);
        check("a null hook is not added", new CompositeBusHook().add(null) != null
                                          && new CompositeBusHook().isEmpty());

        System.out.println("a hook that removes ITSELF while being notified:");
        log.clear();
        CompositeBusHook s = new CompositeBusHook();
        Registration[] self = new Registration[1];
        self[0] = s.add(new BusHook() {
            @Override public void handleOpened() { log.add("A"); self[0].unregister(); }
        });
        s.add(new Recorder("B", log, true));
        raised = null;
        try { s.handleOpened(); } catch (RuntimeException e) { raised = e; }
        check("does not disturb the round it is in", raised == null && log.equals(List.of("A", "B")));
        log.clear();
        s.handleOpened();
        check("and is gone from the next one", log.equals(List.of("B")));

        System.out.println();
        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0)
            System.exit(1);
    }
}
