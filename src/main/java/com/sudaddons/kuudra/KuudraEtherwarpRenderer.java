package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.gizmos.TextGizmo;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

/**
 * Renders a single circle waypoint with a dot in the center, a label showing which supply
 * it targets, and ONE tracer line ending at that exact center dot. The circle and dot only
 * change color when the cursor is aimed directly on the center dot.
 */
public final class KuudraEtherwarpRenderer {
    private static final int DIRECT_COLOR = 0xFF22E58B;
    private static final int FALLBACK_COLOR = 0xFFFFC845;
    private static final int HOVER_COLOR = 0xFF9BFFCE;

    private static final int CIRCLE_SEGMENTS = 28;
    private static final double PRE_LOOK_CIRCLE_RADIUS = 0.28;
    private static final double LANDED_CIRCLE_RADIUS = 0.42;
    private static final double TOP_Y_OFFSET = 0.006;

    // Very tight hover threshold so the circle only changes color when the cursor is on the dot.
    private static final double EXACT_DOT_COS_ANGLE = Math.cos(Math.toRadians(0.22));

    private static final float BASE_CIRCLE_WIDTH = 2.0f;
    private static final float HOVER_CIRCLE_WIDTH = 3.2f;
    private static final float BASE_DOT_SIZE = 4.0f;
    private static final float HOVER_DOT_SIZE = 6.0f;
    private static final float BASE_TRACER_WIDTH = 1.6f;
    private static final float HOVER_TRACER_WIDTH = 2.6f;
    private static final float LABEL_SCALE = 0.85f;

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
                    ? new Vec3(block.getX() + 0.5, block.getY() + 1.0 + TOP_Y_OFFSET, block.getZ() + 0.5)
                    : target.projectedWaypoint();
            Vec3 lookDir = Vec3.directionFromRotation(camera.xRot, camera.yRot);
            Vec3 tracerStart = camera.pos.add(lookDir.scale(0.25));

            // Only change color when the cursor is directly on the center dot.
            boolean cursorOnDot = isCursorOnDot(camera.pos, lookDir, aimPoint);
            int color = cursorOnDot
                    ? HOVER_COLOR
                    : (target.isFallback() ? FALLBACK_COLOR : DIRECT_COLOR);
            float circleWidth = cursorOnDot ? HOVER_CIRCLE_WIDTH : BASE_CIRCLE_WIDTH;
            float dotSize = cursorOnDot ? HOVER_DOT_SIZE : BASE_DOT_SIZE;
            float tracerWidth = cursorOnDot ? HOVER_TRACER_WIDTH : BASE_TRACER_WIDTH;

            String label = target.spot() != null ? target.spot().displayName() : "Supply";
            Vec3 labelPos = landed
                    ? aimPoint.add(0.0, 0.55, 0.0)
                    : aimPoint.add(0.0, PRE_LOOK_CIRCLE_RADIUS + 0.25, 0.0);
            TextGizmo.Style labelStyle = TextGizmo.Style.forColorAndCentered(color).withScale(LABEL_SCALE);

            try (Gizmos.TemporaryCollection ignored =
                         context.levelRenderer().collectPerFrameRenderThreadGizmos()) {
                if (landed) {
                    drawHorizontalCircle(aimPoint, LANDED_CIRCLE_RADIUS, color, circleWidth);
                } else {
                    drawBillboardCircle(aimPoint, camera, PRE_LOOK_CIRCLE_RADIUS, color, circleWidth);
                }
                Gizmos.point(aimPoint, color, dotSize).setAlwaysOnTop();
                Gizmos.line(tracerStart, aimPoint, color, tracerWidth).setAlwaysOnTop();
                Gizmos.billboardText(label, labelPos, labelStyle).setAlwaysOnTop();
            }
        });
    }

    private static void drawBillboardCircle(
            Vec3 center,
            CameraRenderState camera,
            double radius,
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

        Vec3 prev = center.add(right.scale(radius));
        for (int i = 1; i <= CIRCLE_SEGMENTS; i++) {
            double angle = (Math.PI * 2.0 * i) / CIRCLE_SEGMENTS;
            Vec3 next = center
                    .add(right.scale(Math.cos(angle) * radius))
                    .add(up.scale(Math.sin(angle) * radius));
            Gizmos.line(prev, next, color, width).setAlwaysOnTop();
            prev = next;
        }
    }

    private static void drawHorizontalCircle(Vec3 center, double radius, int color, float width) {
        Vec3 prev = new Vec3(center.x + radius, center.y, center.z);
        for (int i = 1; i <= CIRCLE_SEGMENTS; i++) {
            double angle = (Math.PI * 2.0 * i) / CIRCLE_SEGMENTS;
            Vec3 next = new Vec3(
                    center.x + Math.cos(angle) * radius,
                    center.y,
                    center.z + Math.sin(angle) * radius
            );
            Gizmos.line(prev, next, color, width).setAlwaysOnTop();
            prev = next;
        }
    }

    private static boolean isCursorOnDot(Vec3 cameraPos, Vec3 lookDir, Vec3 dotPoint) {
        Vec3 toDot = dotPoint.subtract(cameraPos);
        double distSq = toDot.lengthSqr();
        if (distSq < 1e-8) return true;
        double dot = lookDir.dot(toDot) / Math.sqrt(distSq);
        return dot >= EXACT_DOT_COS_ANGLE;
    }
}
