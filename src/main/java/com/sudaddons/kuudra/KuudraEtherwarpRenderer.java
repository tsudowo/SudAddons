package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * Renders the single Kuudra etherwarp waypoint:
 * <ul>
 *   <li>In {@link KuudraEtherwarpSolver.RenderMode#PRE_LOOK}: a compact camera-facing
 *       corner-tick reticle + tiny center dot at the full projected landing-to-target distance.</li>
 *   <li>In {@link KuudraEtherwarpSolver.RenderMode#LANDED_TARGET}: a subtle top-face outline
 *       directly on the real {@code resolvedBlock} + small center dot.</li>
 * </ul>
 * Always draws ONE tracer line terminating at that exact center point.
 */
public final class KuudraEtherwarpRenderer {
    private static final int DIRECT_COLOR = 0xFF22E58B;
    private static final int FALLBACK_COLOR = 0xFFFFC845;
    private static final int HOVER_COLOR = 0xFF9BFFCE;

    // Compact camera-facing pre-look reticle (fixed small world size, appears tiny at full distance)
    private static final double RETICLE_HALF_SPAN = 0.28;
    private static final double CORNER_TICK_LEN = 0.10;
    // Exact hover precision threshold (~0.35 degrees from the center dot)
    private static final double EXACT_HOVER_COS_ANGLE = Math.cos(Math.toRadians(0.35));

    // Subtle landed-target block top-face outline
    private static final double TOP_Y_OFFSET = 0.005;

    private static final float BASE_OUTLINE_WIDTH = 2.0f;
    private static final float HOVER_OUTLINE_WIDTH = 3.5f;
    private static final float BASE_DOT_SIZE = 3.5f;
    private static final float HOVER_DOT_SIZE = 6.0f;
    private static final float BASE_TRACER_WIDTH = 1.6f;
    private static final float HOVER_TRACER_WIDTH = 2.8f;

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

            boolean hovered = landed
                    ? isLookingAtBlock(minecraft, block)
                    : isLookingExactlyAtPoint(camera.pos, lookDir, aimPoint);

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
                    drawBillboardCornerReticle(aimPoint, camera, color, outlineWidth);
                }
                Gizmos.point(aimPoint, color, dotSize).setAlwaysOnTop();
                Gizmos.line(tracerStart, aimPoint, color, tracerWidth).setAlwaysOnTop();
            }
        });
    }

    /**
     * Draws a camera-facing square corner-tick reticle so it always appears crisp and flat
     * to the player instead of foreshortening into edge-on dashes against vertical geometry.
     */
    private static void drawBillboardCornerReticle(
            Vec3 center,
            CameraRenderState camera,
            int color,
            float width
    ) {
        Vec3 right;
        Vec3 up;
        if (camera.orientation != null) {
            Vector3f r = camera.orientation.transform(new Vector3f(1.0f, 0.0f, 0.0f));
            Vector3f u = camera.orientation.transform(new Vector3f(0.0f, 1.0f, 0.0f));
            right = new Vec3(r.x, r.y, r.z);
            up = new Vec3(u.x, u.y, u.z);
        } else {
            double yawRad = Math.toRadians(camera.yRot);
            right = new Vec3(-Math.cos(yawRad), 0.0, -Math.sin(yawRad));
            up = new Vec3(0.0, 1.0, 0.0);
        }

        double h = RETICLE_HALF_SPAN;
        double t = CORNER_TICK_LEN;

        Vec3 tl = center.add(right.scale(-h)).add(up.scale(h));
        Vec3 tr = center.add(right.scale(h)).add(up.scale(h));
        Vec3 br = center.add(right.scale(h)).add(up.scale(-h));
        Vec3 bl = center.add(right.scale(-h)).add(up.scale(-h));

        // Top-left corner
        Gizmos.line(tl, tl.add(right.scale(t)), color, width).setAlwaysOnTop();
        Gizmos.line(tl, tl.add(up.scale(-t)), color, width).setAlwaysOnTop();
        // Top-right corner
        Gizmos.line(tr, tr.add(right.scale(-t)), color, width).setAlwaysOnTop();
        Gizmos.line(tr, tr.add(up.scale(-t)), color, width).setAlwaysOnTop();
        // Bottom-right corner
        Gizmos.line(br, br.add(right.scale(-t)), color, width).setAlwaysOnTop();
        Gizmos.line(br, br.add(up.scale(t)), color, width).setAlwaysOnTop();
        // Bottom-left corner
        Gizmos.line(bl, bl.add(right.scale(t)), color, width).setAlwaysOnTop();
        Gizmos.line(bl, bl.add(up.scale(t)), color, width).setAlwaysOnTop();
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

    private static boolean isLookingExactlyAtPoint(Vec3 cameraPos, Vec3 lookDir, Vec3 aimPoint) {
        Vec3 toPoint = aimPoint.subtract(cameraPos);
        double distSq = toPoint.lengthSqr();
        if (distSq < 1e-8) return true;
        double dot = lookDir.dot(toPoint) / Math.sqrt(distSq);
        return dot >= EXACT_HOVER_COS_ANGLE;
    }

    private static boolean isLookingAtBlock(Minecraft minecraft, BlockPos targetBlock) {
        HitResult hit = minecraft.hitResult;
        return hit instanceof BlockHitResult blockHit && targetBlock.equals(blockHit.getBlockPos());
    }
}
