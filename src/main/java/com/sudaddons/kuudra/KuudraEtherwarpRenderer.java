package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Renders ONLY a pinpoint 3D aim reticle (compact crosshair jack + center dot) at the
 * projected pre-look waypoint and ONE tracer line terminating at that exact center point.
 */
public final class KuudraEtherwarpRenderer {
    private static final int DIRECT_COLOR = 0xFF22E58B;
    private static final int FALLBACK_COLOR = 0xFFFFC845;
    private static final int HOVER_COLOR = 0xFF9BFFCE;
    private static final double BASE_RETICLE_RADIUS = 0.18;
    private static final double HOVER_RETICLE_RADIUS = 0.23;
    private static final double HOVER_HIT_SIZE = 0.55;
    private static final float BASE_RETICLE_WIDTH = 2.2f;
    private static final float HOVER_RETICLE_WIDTH = 3.6f;
    private static final float BASE_DOT_SIZE = 5.0f;
    private static final float HOVER_DOT_SIZE = 7.5f;
    private static final float BASE_TRACER_WIDTH = 1.8f;
    private static final float HOVER_TRACER_WIDTH = 3.0f;

    private static boolean registered = false;

    private KuudraEtherwarpRenderer() {}

    public static void register() {
        if (registered) return;
        registered = true;
        LevelRenderEvents.BEFORE_GIZMOS.register(context -> {
            if (!SudConfig.etherwarpPreLookEnabled
                    || !KuudraPhaseTracker.isTentaclePhaseActive()) {
                return;
            }
            KuudraEtherwarpSolver.SolvedTarget target = KuudraEtherwarpSolver.getCurrentTarget();
            if (target == null) return;

            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft == null || minecraft.level == null) return;

            CameraRenderState camera = context.levelState().cameraRenderState;
            if (camera == null || !camera.initialized || camera.pos == null) return;

            Vec3 aimPoint = target.projectedWaypoint();
            Vec3 lookDir = Vec3.directionFromRotation(camera.xRot, camera.yRot);
            Vec3 tracerStart = camera.pos.add(lookDir.scale(0.25));

            AABB hoverBox = AABB.ofSize(aimPoint, HOVER_HIT_SIZE, HOVER_HIT_SIZE, HOVER_HIT_SIZE);
            boolean hovered = isAimingAtBox(hoverBox, camera.pos, lookDir);

            int color = hovered
                    ? HOVER_COLOR
                    : (target.isFallback() ? FALLBACK_COLOR : DIRECT_COLOR);
            double arm = hovered ? HOVER_RETICLE_RADIUS : BASE_RETICLE_RADIUS;
            float lineWidth = hovered ? HOVER_RETICLE_WIDTH : BASE_RETICLE_WIDTH;
            float dotSize = hovered ? HOVER_DOT_SIZE : BASE_DOT_SIZE;
            float tracerWidth = hovered ? HOVER_TRACER_WIDTH : BASE_TRACER_WIDTH;

            try (Gizmos.TemporaryCollection ignored =
                         context.levelRenderer().collectPerFrameRenderThreadGizmos()) {
                // Pinpoint 3D crosshair jack centered at exact aimPoint.
                Gizmos.line(aimPoint.add(-arm, 0.0, 0.0), aimPoint.add(arm, 0.0, 0.0), color, lineWidth)
                        .setAlwaysOnTop();
                Gizmos.line(aimPoint.add(0.0, -arm, 0.0), aimPoint.add(0.0, arm, 0.0), color, lineWidth)
                        .setAlwaysOnTop();
                Gizmos.line(aimPoint.add(0.0, 0.0, -arm), aimPoint.add(0.0, 0.0, arm), color, lineWidth)
                        .setAlwaysOnTop();
                // Tiny center dot.
                Gizmos.point(aimPoint, color, dotSize).setAlwaysOnTop();
                // Single tracer terminating at that exact same center point.
                Gizmos.line(tracerStart, aimPoint, color, tracerWidth).setAlwaysOnTop();
            }
        });
    }

    private static boolean isAimingAtBox(AABB box, Vec3 cameraPos, Vec3 lookDir) {
        double range = Math.max(1.0, SudConfig.etherwarpMaxRange);
        Vec3 rayEnd = cameraPos.add(lookDir.scale(range));
        return box.clip(cameraPos, rayEnd).isPresent();
    }
}
