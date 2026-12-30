package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Tracks active Kuudra tentacles during SUPPLIES/KILL phases.
 *
 * <p>Decoupled from any reach-overlay toggle: runs whenever {@link SudConfig#etherwarpPreLookEnabled}
 * is enabled and the encounter is in {@link KuudraPhaseTracker.Phase#SUPPLIES} or
 * {@link KuudraPhaseTracker.Phase#KILL}.
 */
public final class KuudraTentacleTracker {
    private static final double Y_EPSILON = 1e-4;
    private static final Map<Integer, TrackedTentacle> TRACKED = new HashMap<>();
    private static volatile TentacleSnapshot currentSnapshot = new TentacleSnapshot(0L, List.of());
    private static long version = 0L;

    private KuudraTentacleTracker() {}

    public static TentacleSnapshot snapshot() {
        return currentSnapshot;
    }

    public static int trackedCount() {
        return TRACKED.size();
    }

    public static void reset() {
        if (TRACKED.isEmpty() && currentSnapshot.centers().isEmpty()) {
            return;
        }
        TRACKED.clear();
        version++;
        currentSnapshot = new TentacleSnapshot(version, List.of());
    }

    public static void tick(Minecraft client) {
        if (!SudConfig.etherwarpPreLookEnabled
                || !KuudraPhaseTracker.isTentaclePhaseActive()
                || client == null
                || client.level == null) {
            reset();
            return;
        }

        ClientLevel level = client.level;
        boolean changed = false;

        for (TrackedTentacle tentacle : TRACKED.values()) {
            tentacle.seenThisTick = false;
        }

        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof AbstractCubeMob cube)) continue;
            if (!isTentacleCandidate(cube)) continue;

            int id = cube.getId();
            double y = cube.getY();
            TrackedTentacle tracked = TRACKED.get(id);
            if (tracked == null) {
                tracked = new TrackedTentacle(cube.getX(), cube.getZ(), y);
                TRACKED.put(id, tracked);
                changed = true;
            } else {
                tracked.seenThisTick = true;
                tracked.staleTicks = 0;
                if (y < tracked.lastY - Y_EPSILON) {
                    tracked.fallingTicks++;
                    if (!tracked.hidden
                            && tracked.fallingTicks >= KuudraConstants.TENTACLE_FALLING_HIDE_TICKS) {
                        tracked.hidden = true;
                        changed = true;
                    }
                } else if (y > tracked.lastY + Y_EPSILON) {
                    tracked.fallingTicks = 0;
                    if (tracked.hidden) {
                        tracked.hidden = false;
                        changed = true;
                    }
                }
                tracked.lastY = y;
            }
        }

        Iterator<Map.Entry<Integer, TrackedTentacle>> iterator = TRACKED.entrySet().iterator();
        while (iterator.hasNext()) {
            TrackedTentacle tracked = iterator.next().getValue();
            if (tracked.seenThisTick) continue;
            tracked.staleTicks++;
            if (tracked.staleTicks >= KuudraConstants.TENTACLE_STALE_EXPIRE_TICKS) {
                if (!tracked.hidden) {
                    changed = true;
                }
                iterator.remove();
            }
        }

        if (changed) {
            publishSnapshot();
        }
    }

    private static boolean isTentacleCandidate(AbstractCubeMob cube) {
        if (!cube.isInvisible()) return false;
        if (cube.getSize() == KuudraConstants.KUUDRA_BOSS_CUBE_SIZE) return false;
        if (cube.hasCustomName()) return false;
        double x = cube.getX();
        double z = cube.getZ();
        if (!KuudraConstants.isWithinArenaXZ(x, z)) return false;
        if (KuudraConstants.isInsideBridgeAnimationBounds(x, z)) return false;
        return KuudraConstants.matchesKnownTentacleSpot(x, z);
    }

    private static void publishSnapshot() {
        List<TentacleCenter> active = new ArrayList<>();
        for (TrackedTentacle tracked : TRACKED.values()) {
            if (!tracked.hidden) {
                active.add(new TentacleCenter(tracked.anchorX, tracked.anchorZ));
            }
        }
        version++;
        currentSnapshot = new TentacleSnapshot(version, List.copyOf(active));
    }

    public record TentacleCenter(double x, double z) {}

    public record TentacleSnapshot(long version, List<TentacleCenter> centers) {}

    private static final class TrackedTentacle {
        final double anchorX;
        final double anchorZ;
        double lastY;
        int fallingTicks = 0;
        int staleTicks = 0;
        boolean hidden = false;
        boolean seenThisTick = true;

        TrackedTentacle(double anchorX, double anchorZ, double initialY) {
            this.anchorX = anchorX;
            this.anchorZ = anchorZ;
            this.lastY = initialY;
        }
    }
}
