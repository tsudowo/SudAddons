package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Renders ONLY a thin top-face outline of the target block (4 perimeter lines + small center dot)
 * and ONE tracer line terminating at that exact center point.
 */
public final class KuudraEtherwarpRenderer {
    private static final int DIRECT_COLOR = 0xFF22E58B;
    private static final int FALLBACK_COLOR = 0xFFFFC845;
    private static final int HOVER_COLOR = 0xFF9BFFCE;
    private static final double TOP_HALF_EXTENT = 0.5;
    private static final double TOP_Y_OFFSET = 0.005;
    private static final double HOVER_HIT_SIZE = 0.6;
    private static final float BASE_OUTLINE_WIDTH = 2.0f;
    private static final float HOVER_OUTLINE_WIDTH = 3.5f;
    private static final float BASE_DOT_SIZE = 4.5f;
    private static final float HOVER_DOT_SIZE = 7.0f;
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
            float outlineWidth = hovered ? HOVER_OUTLINE_WIDTH : BASE_OUTLINE_WIDTH;
            float dotSize = hovered ? HOVER_DOT_SIZE : BASE_DOT_SIZE;
            float tracerWidth = hovered ? HOVER_TRACER_WIDTH : BASE_TRACER_WIDTH;

            double y = aimPoint.y + TOP_Y_OFFSET;
            Vec3 c00 = new Vec3(aimPoint.x - TOP_HALF_EXTENT, y, aimPoint.z - TOP_HALF_EXTENT);
            Vec3 c10 = new Vec3(aimPoint.x + TOP_HALF_EXTENT, y, aimPoint.z - TOP_HALF_EXTENT);
            Vec3 c11 = new Vec3(aimPoint.x + TOP_HALF_EXTENT, y, aimPoint.z + TOP_HALF_EXTENT);
            Vec3 c01 = new Vec3(aimPoint.x - TOP_HALF_EXTENT, y, aimPoint.z + TOP_HALF_EXTENT);

            try (Gizmos.TemporaryCollection ignored =
                         context.levelRenderer().collectPerFrameRenderThreadGizmos()) {
                // Thin top-face perimeter outline (4 lines).
                Gizmos.line(c00, c10, color, outlineWidth).setAlwaysOnTop();
                Gizmos.line(c10, c11, color, outlineWidth).setAlwaysOnTop();
                Gizmos.line(c11, c01, color, outlineWidth).setAlwaysOnTop();
                Gizmos.line(c01, c00, color, outlineWidth).setAlwaysOnTop();
                // Small center dot.
                Gizmos.point(aimPoint, color, dotSize).setAlwaysOnTop();
                // Single tracer ending at that exact center point.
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
