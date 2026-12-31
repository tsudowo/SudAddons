package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Renders ONLY the single projected pre-look waypoint (with hover feedback)
 * and ONE tracer line from the camera look origin to that waypoint.
 */
public final class KuudraEtherwarpRenderer {
    private static final int DIRECT_STROKE = 0xFF22E58B;
    private static final int DIRECT_FILL = 0x3822E58B;
    private static final int FALLBACK_STROKE = 0xFFFFC845;
    private static final int FALLBACK_FILL = 0x38FFC845;
    private static final int HOVER_STROKE = 0xFF9BFFCE;
    private static final int HOVER_FILL = 0x604ADE80;
    private static final float BASE_STROKE_WIDTH = 2.5f;
    private static final float HOVER_STROKE_WIDTH = 4.0f;
    private static final float BASE_TRACER_WIDTH = 2.0f;
    private static final float HOVER_TRACER_WIDTH = 3.2f;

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

            Vec3 preLookPoint = target.preLookPoint();
            AABB box = AABB.ofSize(preLookPoint, 1.0, 1.0, 1.0).inflate(0.004);
            Vec3 lookDir = Vec3.directionFromRotation(camera.xRot, camera.yRot);
            Vec3 tracerStart = camera.pos.add(lookDir.scale(0.25));

            boolean hovered = isAimingAtBox(box, camera.pos, lookDir);
            int stroke = hovered
                    ? HOVER_STROKE
                    : (target.isFallback() ? FALLBACK_STROKE : DIRECT_STROKE);
            int fill = hovered
                    ? HOVER_FILL
                    : (target.isFallback() ? FALLBACK_FILL : DIRECT_FILL);
            float strokeWidth = hovered ? HOVER_STROKE_WIDTH : BASE_STROKE_WIDTH;
            float tracerWidth = hovered ? HOVER_TRACER_WIDTH : BASE_TRACER_WIDTH;

            try (Gizmos.TemporaryCollection ignored =
                         context.levelRenderer().collectPerFrameRenderThreadGizmos()) {
                Gizmos.cuboid(box, GizmoStyle.strokeAndFill(stroke, strokeWidth, fill))
                        .setAlwaysOnTop();
                Gizmos.line(tracerStart, preLookPoint, stroke, tracerWidth)
                        .setAlwaysOnTop();
            }
        });
    }

    private static boolean isAimingAtBox(AABB box, Vec3 cameraPos, Vec3 lookDir) {
        double range = Math.max(1.0, SudConfig.etherwarpMaxRange);
        Vec3 rayEnd = cameraPos.add(lookDir.scale(range));
        return box.clip(cameraPos, rayEnd).isPresent();
    }
}
