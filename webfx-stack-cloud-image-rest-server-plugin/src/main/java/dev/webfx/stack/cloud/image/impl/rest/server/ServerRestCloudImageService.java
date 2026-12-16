package dev.webfx.stack.cloud.image.impl.rest.server;

import dev.webfx.platform.boot.spi.ApplicationModuleBooter;
import dev.webfx.platform.conf.ConfigLoader;
import dev.webfx.platform.util.vertx.VertxInstance;
import dev.webfx.stack.cloud.image.CloudImageService;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.handler.BodyHandler;

import static dev.webfx.platform.util.http.HttpResponseStatus.*;

/**
 * @author Bruno Salmon
 */
public final class ServerRestCloudImageService implements ApplicationModuleBooter {

    private static final String CONFIG_PATH = "webfx.stack.cloud.image.rest";

    @Override
    public String getModuleName() {
        return "webfx-stack-cloud-image-server";
    }

    @Override
    public int getBootLevel() {
        return ApplicationModuleBooter.COMMUNICATION_REGISTER_BOOT_LEVEL;
    }

    @Override
    public void bootModule() {
        ConfigLoader.onConfigLoaded(CONFIG_PATH, config -> {
            String existsPath = config.getString("existsPath");
            String urlPatternPath = config.getString("urlPatternPath");

            Router router = VertxInstance.getHttpRouter();

            // REST API for `exists`
            router.route(existsPath)
                .handler(BodyHandler.create())
                .handler(ctx -> {
                    HttpServerRequest request = ctx.request();
                    String id = request.getParam("id");
                    CloudImageService.exists(id)
                            .onFailure(err -> ctx.response().setStatusCode(SERVICE_UNAVAILABLE_503).send())
                            .onSuccess(exists -> ctx.response().setStatusCode(exists ? OK_200 : NO_CONTENT_204).end());
                });

            // REST API for `url pattern`
            router.route(urlPatternPath)
                .handler(BodyHandler.create())
                .handler(ctx -> ctx.response().end(CloudImageService.urlPattern()));

            // There is NO upload and NO delete route here any more (removed 2026-12-16). Both took the storage key
            // from the query string and checked nobody -- an HTTP route has no session to check -- so anyone could
            // write or delete any image. An application that needs them authorises the caller where it is known,
            // on the bus, and uploads with a ticket issued there: see Modality's /rest/cloud-image/upload and the
            // bus endpoints modality/service/image/prepareUpload and modality/service/image/delete. The uploadPath
            // and deletePath configuration keys are no longer read.
            });
    }

}
