package com.ouisani.aios.core.network;

import com.ouisani.aios.core.controlplane.integration.ControlPlaneGatewayComposition;
import io.javalin.Javalin;

import java.util.Objects;

/**
 * The single transport assembly point for the versioned control-plane API.
 *
 * <p>Each domain route class remains small and independently testable.  This
 * module owns their composition so {@link AppGateway} does not need to know
 * the individual v1 resource paths and {@link SyscallServer} does not create
 * a second assembly path.</p>
 */
public final class ControlPlaneRouteModule {

    private ControlPlaneRouteModule() {
    }

    public static void attachTo(Javalin app, ControlPlaneGatewayComposition composition) {
        Objects.requireNonNull(app, "Javalin app must not be null");
        Objects.requireNonNull(composition, "control-plane composition must not be null");
        ControlPlaneApiV1Routes.attachTo(app, composition);
        ControlPlaneApiV1AdvancedRoutes.attachTo(app, composition);
        ControlPlaneApiV1RunControlRoutes.attachTo(app, composition);
        ControlPlaneMemoryRoutes.attachTo(app, composition);
    }
}
