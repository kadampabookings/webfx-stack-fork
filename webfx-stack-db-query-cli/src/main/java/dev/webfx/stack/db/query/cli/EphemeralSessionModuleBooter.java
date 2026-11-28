package dev.webfx.stack.db.query.cli;

import dev.webfx.platform.boot.spi.ApplicationModuleBooter;

/**
 * Swaps the session store before anything can capture the old one.
 *
 * <h3>Why a booter, and why level 1</h3>
 *
 * <p>{@link EphemeralSessionStore#install()} was first called from the application's own entry point,
 * which is as early as a program can act — and it was still too late. {@code ClientSideStateSession} holds
 * its instance in a {@code static final} field, so the store is captured the moment that class is LOADED,
 * and the communication layer loads it at boot level 4. A swap after that leaves the live session holding
 * the real store, which is exactly what the evidence said: the clear worked on every run and a session was
 * written again before the next one, so the file never emptied for longer than a command took to start.
 *
 * <p>Level 1 is before resource bundles, serial codecs, configuration and communication alike. Nothing
 * this module cares about has run, and nothing has had a chance to take a reference.
 *
 * <h3>The declaration is the part that goes wrong</h3>
 *
 * <p>A provider declared in a library does nothing until WebFX regenerates the EXECUTABLE's files from it,
 * and that regeneration happens per repository: {@code webfx update} here wires this module and leaves the
 * application's own {@code module-info} and services untouched. Three KBS plugins have shipped inert on
 * exactly that, so this one is checkable rather than hoped for — {@code install()} is still called from the
 * application's entry point as well. If this booter wired, that later call finds nothing to remove and
 * says nothing; if it did not, the tool goes on announcing a removal on every run. The symptom names the
 * cause, which is the only reason a second call is worth keeping.
 *
 * @author Claude Code
 */
public final class EphemeralSessionModuleBooter implements ApplicationModuleBooter {

    @Override
    public String getModuleName() {
        return "webfx-stack-db-query-cli";
    }

    @Override
    public int getBootLevel() {
        return RESOURCE_BUNDLE_BOOT_LEVEL; // 1 — before codecs, configuration and the bus
    }

    @Override
    public void bootModule() {
        EphemeralSessionStore.install("boot level 1");
    }
}
