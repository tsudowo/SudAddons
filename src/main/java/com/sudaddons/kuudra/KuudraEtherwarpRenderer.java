package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Renders the single Kuudra etherwarp waypoint:
 * <ul>
 *   <li>In {@link KuudraEtherwarpSolver.RenderMode#PRE_LOOK}: a tight inner frame
 *       (0.50 block span with short corner ticks + tiny center dot) at the projected pre-look point.</li>
 *   <li>In {@link KuudraEtherwarpSolver.RenderMode#LANDED_TARGET}: a subtle top-face outline
 *       directly on the real {@code resolvedBlock} + small center dot.</li>
 * </ul>
 * Always draws ONE tracer line terminating at that exact center point.
 */
public final class KuudraEtherwarpRenderer {
    private static final int DIRECT_COLOR = 0xFF22E58B;
    private static final int FALLBACK_COLOR = 0xFFFFC845;
    private static final int HOVER_COLOR = 0xFF9BFFCE;

    // Tight inner pre-look reticle (0.50 block span with short corner ticks)
    private static final double RETICLE_HALF_SPAN = 0.25;
    private static final double CORNER_TICK_LEN = 0.10;
    private static final double PRE_LOOK_HOVER_SIZE = 0.50;

    // Subtle landed-target block top-face outline
    private static final double TOP_Y_OFFSET = 0.005;

    private static final float BASE_OUTLINE_WIDTH = 2.0f;
    private static final float HOVER_OUTLINE_WIDTH = 3.5f;
    private static final float BASE_DOT_SIZE = 4.0f;
    private static final float HOVER_DOT_SIZE = 6.5f;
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

            boolean landed = target.mode() == KuudraEtherwarpSolver.RenderMode.LANDED_TARGET;
            BlockPos block = target.resolvedBlock();
            Vec3 aimPoint = landed
                    ? new Vec3(block.getX() + 0.5, block.getY() + 1.0, block.getZ() + 0.5)
                    : target.projectedWaypoint();
            Vec3 lookDir = Vec3.directionFromRotation(camera.xRot, camera.yRot);
            Vec3 tracerStart = camera.pos.add(lookDir.scale(0.25));

            AABB hoverBox = landed
                    ? new AABB(block).inflate(0.05)
                    : AABB.ofSize(aimPoint, PRE_LOOK_HOVER_SIZE, PRE_LOOK_HOVER_SIZE, PRE_LOOK_HOVER_SIZE);
            boolean hovered = isAimingAtBox(hoverBox, camera.pos, lookDir);

            int color = hovered
                    ? HOVER_COLOR
                    : (target.isFallback() ? FALLBACK_COLOR : DIRECT_COLOR);
            float outlineWidth = hovered ? HOVER_OUTLINE_WIDTH : BASE_OUTLINE_WIDTH;
            float dotSize = hovered ? HOVER_DOT_SIZE : BASE_DOT_SIZE;
            float tracerWidth = hovered ? HOVER_TRACER_WIDTH : BASE_TRACER_WIDTH;

            try (Gizmos.TemporaryCollection ignored =
                         context.levelRenderer().collectPerFrameRenderThreadGizmos()) {
                if (landed) {
                    drawTopFaceOutline(block, color, outlineWidth);
                } else {
                    drawCornerTickReticle(aimPoint, color, outlineWidth);
                }
                Gizmos.point(aimPoint, color, dotSize).setAlwaysOnTop();
                Gizmos.line(tracerStart, aimPoint, color, tracerWidth).setAlwaysOnTop();
            }
        });
    }

    private static void drawCornerTickReticle(Vec3 center, int color, float width) {
        double y = center.y + TOP_Y_OFFSET;
        double minX = center.x - RETICLE_HALF_SPAN;
        double maxX = center.x + RETICLE_HALF_SPAN;
        double minZ = center.z - RETICLE_HALF_SPAN;
        double maxZ = center.z + RETICLE_HALF_SPAN;
        double t = CORNER_TICK_LEN;

        // (-X, -Z) corner
        Gizmos.line(new Vec3(minX, y, minZ), new Vec3(minX + t, y, minZ), color, width).setAlwaysOnTop();
        Gizmos.line(new Vec3(minX, y, minZ), new Vec3(minX, y, minZ + t), color, width).setAlwaysOnTop();
        // (+X, -Z) corner
        Gizmos.line(new Vec3(maxX, y, minZ), new Vec3(maxX - t, y, minZ), color, width).setAlwaysOnTop();
        Gizmos.line(new Vec3(maxX, y, minZ), new Vec3(maxX, y, minZ + t), color, width).setAlwaysOnTop();
        // (+X, +Z) corner
        Gizmos.line(new Vec3(maxX, y, maxZ), new Vec3(maxX - t, y, maxZ), color, width).setAlwaysOnTop();
        Gizmos.line(new Vec3(maxX, y, maxZ), new Vec3(maxX, y, maxZ - t), color, width).setAlwaysOnTop();
        // (-X, +Z) corner
        Gizmos.line(new Vec3(minX, y, maxZ), new Vec3(minX + t, y, maxZ), color, width).setAlwaysOnTop();
        Gizmos.line(new Vec3(minX, y, maxZ), new Vec3(minX, y, maxZ - t), color, width).setAlwaysOnTop();
    }

    private static void drawTopFaceOutline(BlockPos block, int color, float width) {
        double y = block.getY() + 1.0 + TOP_Y_OFFSET;
        double minX = block.getX();
        double maxX = block.getX() + 1.0;
        double minZ = block.getZ();
        double maxZ = block.getZ() + 1.0;
        Vec3 c00 = new Vec3(minX, y, minZ);
        Vec3 c10 = new Vec3(maxX, y, minZ);
        Vec3 c11 = new Vec3(maxX, y, maxZ);
        Vec3 c01 = new Vec3(minX, y, maxZ);
        Gizmos.line(c00, c10, color, width).setAlwaysOnTop();
        Gizmos.line(c10, c11, color, width).setAlwaysOnTop();
        Gizmos.line(c11, c01, color, width).setAlwaysOnTop();
        Gizmos.line(c01, c00, color, width).setAlwaysOnTop();
    }

    private static boolean isAimingAtBox(AABB box, Vec3 cameraPos, Vec3 lookDir) {
        double range = Math.max(1.0, SudConfig.etherwarpMaxRange);
        Vec3 rayEnd = cameraPos.add(lookDir.scale(range));
        return box.clip(cameraPos, rayEnd).isPresent();
    }
}
