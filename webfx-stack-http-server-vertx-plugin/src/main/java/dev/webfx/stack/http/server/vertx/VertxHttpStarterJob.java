package dev.webfx.stack.http.server.vertx;

import dev.webfx.platform.boot.spi.ApplicationJob;
import dev.webfx.platform.console.Console;
import dev.webfx.platform.util.vertx.VertxInstance;

/**
 * @author Bruno Salmon
 */
public final class VertxHttpStarterJob implements ApplicationJob {

    private String verticleDeployID;

    @Override
    public void onStart() {
        // No HTTP options means the configuration did not load (ex: an encrypted conf file whose passphrase was
        // refused - the loader then fails the WHOLE configuration, and nothing waiting on it is called) or has no
        // HTTP section. Every other module is then unconfigured too, so this is not a server to start: thrown, so
        // that the server's boot abort stops the process with the cause logged above, instead of deploying a
        // verticle that fails on the null options while the process stays up announcing a successful boot.
        // The options are set by a config callback during module boot (level 4), long before jobs start (level 9):
        // the configuration loads synchronously at level 2, and a completed load calls its waiters at once.
        if (VertxHttpModuleBooter.OPTIONS_CONFIGURATION == null)
            throw new IllegalStateException("No HTTP server configuration loaded: the configuration failed to load or"
                + " has no HTTP options - see the errors above. Not starting an HTTP server that has none.");
        VertxHttpRouterConfigurator.finaliseRouter();
        VertxInstance.getVertx().deployVerticle(new VertxHttpVerticle())
                .onFailure(e -> Console.log("❌ Error while deploying VertxHttpVerticle: " + e.getMessage()))
                .onSuccess(deployID -> verticleDeployID = deployID);
    }

    @Override
    public void onStop() {
        // Tell the load balancer we're draining: /health now returns 503 so the ALB stops routing
        VertxHttpRouterConfigurator.serverReady = false;
        if (verticleDeployID != null)
            VertxInstance.getVertx().undeploy(verticleDeployID);
    }
}
