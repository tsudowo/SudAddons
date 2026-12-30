package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Renders ONLY the single winning etherwarp pre-look target block (with hover feedback)
 * and ONE tracer line from the camera look origin to that block.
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

            BlockPos block = target.block();
            AABB box = new AABB(block).inflate(0.004);
            Vec3 lookDir = Vec3.directionFromRotation(camera.xRot, camera.yRot);
            Vec3 tracerStart = camera.pos.add(lookDir.scale(0.25));
            Vec3 targetCenter = Vec3.atCenterOf(block);

            boolean hovered = isAimingAtBlock(minecraft, box, camera.pos, lookDir, block);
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
                Gizmos.line(tracerStart, targetCenter, stroke, tracerWidth)
                        .setAlwaysOnTop();
            }
        });
    }

    private static boolean isAimingAtBlock(
            Minecraft minecraft,
            AABB box,
            Vec3 cameraPos,
            Vec3 lookDir,
            BlockPos targetBlock
    ) {
        HitResult hit = minecraft.hitResult;
        if (hit instanceof BlockHitResult blockHit && targetBlock.equals(blockHit.getBlockPos())) {
            return true;
        }
        double range = Math.max(1.0, SudConfig.etherwarpMaxRange);
        Vec3 rayEnd = cameraPos.add(lookDir.scale(range));
        return box.clip(cameraPos, rayEnd).isPresent();
    }
}
