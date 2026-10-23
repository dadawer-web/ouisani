package com.ouisani.aios.core.network;

import com.ouisani.aios.core.controlplane.application.ApprovalService;
import com.ouisani.aios.core.controlplane.application.MissionRoutePort;
import com.ouisani.aios.core.controlplane.application.RunApplicationService;
import com.ouisani.aios.core.controlplane.integration.LegacyApprovalAdapter;
import com.ouisani.aios.core.controlplane.integration.LegacyMissionRouteAdapter;
import io.javalin.Javalin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;

/**
 * Explicit compatibility assembly for the old {@code /api} console routes.
 *
 * <p>The adapter keeps the old paths and payloads intact while making their
 * dependencies visible at one boundary.  It is only installed by the
 * experimental profile; local/test/team profiles do not expose these legacy
 * side-effect routes.  New callers must use {@code /api/v1}.</p>
 */
@Deprecated(forRemoval = false)
public final class LegacyControlPlaneApiAdapter {

    private static final Logger log = LoggerFactory.getLogger(
            LegacyControlPlaneApiAdapter.class);

    private LegacyControlPlaneApiAdapter() {
    }

    public static void attachTo(Javalin app, MissionRoutePort missions,
                                RunApplicationService runControls,
                                ApprovalService approvals) {
        Objects.requireNonNull(app, "Javalin app must not be null");
        log.warn("[Gateway] legacy /api Mission/Run/Approval routes are deprecated; "
                + "use /api/v1 control-plane routes");

        MissionRoutes.attachTo(app, missions == null ? new LegacyMissionRouteAdapter() : missions);
        RunRoutes.attachTo(app, runControls);
        PermissionApprovalRoutes.attachTo(app, approvals == null
                ? null : new LegacyApprovalAdapter(approvals));
    }
}
