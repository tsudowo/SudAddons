package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Computes a stable post-pearl etherwarp pre-look waypoint anchored to a fixed
 * pearl landing origin (or live thrown pearl landing when in flight).
 *
 * <p>1) Resolves the real destination block and runs the 3D tentacle sphere check
 *    and etherwarp block-legality ring search on that real block to get {@code resolvedBlock}.
 * <br>2) Determines {@code pearlLanding} without crosshair drift (live thrown pearl if in flight,
 *    otherwise the fixed default landing block from {@link KuudraConstants#PRE_SPOTS}).
 * <br>3) Projects the visual waypoint to {@code playerEye + (resolvedBlockCenter - pearlLanding)}
 *    without running block-validity checks on the projected point.
 */
public final class KuudraEtherwarpSolver {
    private static final int VERTICAL_SEARCH_RADIUS = 4;
    private static final double STANDING_EYE_HEIGHT = 1.62;
    private static final Pattern NO_PRE_PATTERN = Pattern.compile(
            "\\bno\\s+(triangle|tri|equals|eq|=|slash|/|x\\s*cannon|xcannon|cannon|x|shop|square|sq)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Set<KuudraConstants.SupplySpot> MISSING_SPOTS =
            EnumSet.noneOf(KuudraConstants.SupplySpot.class);
    private static CacheKey lastCacheKey = null;
    private static BlockPos cachedResolvedBlock = null;
    private static boolean cachedFallback = false;
    private static double cachedDistToDesiredSq = 0.0;
    private static volatile SolvedTarget currentTarget = null;
    private static volatile StatusSnapshot statusSnapshot =
            new StatusSnapshot(null, null, null, null, false);

    private KuudraEtherwarpSolver() {}

    public static SolvedTarget getCurrentTarget() {
        return currentTarget;
    }

    public static StatusSnapshot getStatusSnapshot() {
        return statusSnapshot;
    }

    public static void reset() {
        MISSING_SPOTS.clear();
        lastCacheKey = null;
        cachedResolvedBlock = null;
        cachedFallback = false;
        cachedDistToDesiredSq = 0.0;
        currentTarget = null;
        statusSnapshot = new StatusSnapshot(null, null, null, null, false);
    }

    public static void onChatMessage(Component message) {
        if (message == null || !KuudraPhaseTracker.isTentaclePhaseActive()) return;
        String plain = KuudraPhaseTracker.stripFormatting(message.getString()).trim();
        if (plain.isEmpty()) return;

        Matcher noPre = NO_PRE_PATTERN.matcher(plain);
        if (noPre.find()) {
            KuudraConstants.SupplySpot missing = KuudraConstants.SupplySpot.parse(noPre.group(1));
            if (missing != null) {
                MISSING_SPOTS.add(missing);
                lastCacheKey = null;
            }
        }
    }

    public static void tick(Minecraft client) {
        if (!SudConfig.etherwarpPreLookEnabled
                || !KuudraPhaseTracker.isTentaclePhaseActive()
                || client == null
                || client.level == null
                || client.player == null) {
            lastCacheKey = null;
            cachedResolvedBlock = null;
            currentTarget = null;
            statusSnapshot = new StatusSnapshot(null, null, null, null, false);
            return;
        }

        ClientLevel level = client.level;
        LocalPlayer player = client.player;
        Vec3 playerPos = player.position();
        Vec3 playerEye = player.getEyePosition();

        DestinationResolution resolution = resolveDestination(playerPos);
        if (resolution == null) {
            lastCacheKey = null;
            cachedResolvedBlock = null;
            currentTarget = null;
            statusSnapshot = new StatusSnapshot(null, null, null, null, false);
            return;
        }

        // Step 2: Anchor pearlLanding without crosshair drift (never simulate from player.getLookAngle()).
        Vec3 pearlLanding = resolvePearlLanding(level, player, resolution.preSpot());
        Vec3 rangeOriginEye = pearlLanding == null
                ? playerEye
                : new Vec3(pearlLanding.x, pearlLanding.y + STANDING_EYE_HEIGHT, pearlLanding.z);

        BlockPos destinationBlock = resolution.destinationBlock();
        KuudraTentacleTracker.TentacleSnapshot snapshot = KuudraTentacleTracker.snapshot();
        BlockPos pearlOriginBlock = BlockPos.containing(rangeOriginEye);
        double safetyMargin = Math.max(0.0, SudConfig.etherwarpSafetyMargin);
        double maxRange = Math.max(1.0, SudConfig.etherwarpMaxRange);
        int searchRadius = Math.max(1, Math.min(32, SudConfig.etherwarpSearchRadius));

        CacheKey key = new CacheKey(
                pearlOriginBlock,
                destinationBlock,
                snapshot.version(),
                Double.doubleToLongBits(safetyMargin),
                Double.doubleToLongBits(maxRange),
                searchRadius
        );
        if (!key.equals(lastCacheKey)) {
            SafeBlockResult safe = solveSafeBlock(
                    level,
                    rangeOriginEye,
                    destinationBlock,
                    snapshot,
                    safetyMargin,
                    maxRange,
                    searchRadius
            );
            lastCacheKey = key;
            if (safe == null) {
                cachedResolvedBlock = null;
                cachedFallback = false;
                cachedDistToDesiredSq = 0.0;
            } else {
                cachedResolvedBlock = safe.block();
                cachedFallback = safe.isFallback();
                cachedDistToDesiredSq = safe.distanceToDesiredSq();
            }
        }

        if (cachedResolvedBlock == null) {
            currentTarget = null;
            statusSnapshot = new StatusSnapshot(
                    resolution.spot(),
                    destinationBlock,
                    null,
                    pearlLanding,
                    false
            );
            return;
        }

        // Step 3: Project the visual waypoint for pre-look without running block-validity checks on it.
        Vec3 resolvedCenter = Vec3.atCenterOf(cachedResolvedBlock);
        Vec3 preLookPoint = pearlLanding == null
                ? resolvedCenter
                : playerEye.add(resolvedCenter.subtract(pearlLanding));

        currentTarget = new SolvedTarget(
                cachedResolvedBlock,
                destinationBlock,
                pearlLanding,
                preLookPoint,
                cachedFallback,
                cachedDistToDesiredSq
        );
        statusSnapshot = new StatusSnapshot(
                resolution.spot(),
                destinationBlock,
                cachedResolvedBlock,
                pearlLanding,
                cachedFallback
        );
    }

    /**
     * Resolves the real destination block (e.g., SQUARE at -140, 79, -90 for EQUALS
     * unless overridden by party chat or /sud etherwarp spot) along with the active pre-spot.
     */
    private static DestinationResolution resolveDestination(Vec3 playerPos) {
        String configured = SudConfig.kuudraPreSpot == null
                ? "AUTO"
                : SudConfig.kuudraPreSpot.trim().toUpperCase(Locale.ROOT);
        boolean hasOverride = !"AUTO".equals(configured);

        KuudraConstants.PreSpotDef activePreSpot = findNearestPreSpotInRange(playerPos);
        KuudraConstants.SupplySpot spot = null;
        if (hasOverride) {
            KuudraConstants.SupplySpot parsed = KuudraConstants.SupplySpot.parse(configured);
            if (parsed != null && !MISSING_SPOTS.contains(parsed)) {
                spot = parsed;
                KuudraConstants.PreSpotDef overridePre = KuudraConstants.findPreSpot(parsed);
                if (overridePre != null) {
                    activePreSpot = overridePre;
                }
            }
        }

        if (spot == null) {
            if (activePreSpot != null) {
                spot = activePreSpot.spot();
            } else {
                spot = KuudraConstants.SupplySpot.EQUALS;
                activePreSpot = KuudraConstants.findPreSpot(KuudraConstants.SupplySpot.EQUALS);
            }
        }

        // Default EQUALS -> SQUARE when offline / no explicit override is set.
        if (!hasOverride && spot == KuudraConstants.SupplySpot.EQUALS) {
            spot = KuudraConstants.SupplySpot.SQUARE;
            if (activePreSpot == null) {
                activePreSpot = KuudraConstants.findPreSpot(KuudraConstants.SupplySpot.EQUALS);
            }
        }

        BlockPos destinationBlock = destinationBlockForSpot(spot, playerPos);
        if (destinationBlock == null) {
            return null;
        }
        return new DestinationResolution(spot, activePreSpot, destinationBlock);
    }

    /**
     * Returns the live thrown pearl's simulated landing if the player has a pearl in flight;
     * otherwise returns the fixed default pearl landing coordinate from {@link KuudraConstants#PRE_SPOTS}.
     * Never simulates from {@code player.getLookAngle()}.
     */
    private static Vec3 resolvePearlLanding(
            ClientLevel level,
            LocalPlayer player,
            KuudraConstants.PreSpotDef activePreSpot
    ) {
        Vec3 thrownLanding = simulateThrownPearlLanding(level, player);
        if (thrownLanding != null) {
            return thrownLanding;
        }

        KuudraConstants.PreSpotDef preSpot = activePreSpot;
        if (preSpot == null) {
            preSpot = KuudraConstants.findPreSpot(KuudraConstants.SupplySpot.EQUALS);
        }
        if (preSpot != null && !preSpot.defaults().isEmpty()) {
            BlockPos landingBlock = preSpot.defaults().getFirst();
            return new Vec3(
                    landingBlock.getX() + 0.5,
                    landingBlock.getY() + 1.0,
                    landingBlock.getZ() + 0.5
            );
        }
        return null;
    }

    private static Vec3 simulateThrownPearlLanding(ClientLevel level, LocalPlayer player) {
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof ThrownEnderpearl pearl) || pearl.getOwner() != player) continue;

            Vec3 pos = pearl.position();
            Vec3 vel = pearl.getDeltaMovement();
            for (int tick = 0; tick < KuudraConstants.PEARL_SIM_MAX_TICKS; tick++) {
                Vec3 next = pos.add(vel);
                BlockHitResult hit = level.clip(new ClipContext(
                        pos,
                        next,
                        ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE,
                        pearl
                ));
                if (hit.getType() == HitResult.Type.BLOCK) {
                    return hit.getLocation();
                }
                pos = next;
                vel = vel.scale(KuudraConstants.PEARL_SIM_DRAG);
                vel = new Vec3(vel.x, vel.y - KuudraConstants.PEARL_SIM_GRAVITY, vel.z);
            }
            return null;
        }
        return null;
    }

    private static KuudraConstants.PreSpotDef findNearestPreSpotInRange(Vec3 playerPos) {
        KuudraConstants.PreSpotDef best = null;
        double bestDistSq = KuudraConstants.PRE_RANGE_SQ;
        for (KuudraConstants.PreSpotDef def : KuudraConstants.PRE_SPOTS) {
            if (MISSING_SPOTS.contains(def.spot())) continue;
            double distSq = distanceSqXZ(playerPos, def.pos());
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                best = def;
            }
        }
        return best;
    }

    private static BlockPos destinationBlockForSpot(KuudraConstants.SupplySpot spot, Vec3 playerPos) {
        if (spot == null) return null;
        for (KuudraConstants.SupplyGroup group : KuudraConstants.SUPPLY_GROUPS) {
            if (group.spot() == spot) {
                Vec3 pos = KuudraConstants.resolveGroupTarget(group, playerPos);
                if (pos != null) {
                    return BlockPos.containing(pos.x, Math.floor(pos.y), pos.z);
                }
            }
        }
        KuudraConstants.PreSpotDef preSpot = KuudraConstants.findPreSpot(spot);
        if (preSpot != null && !preSpot.defaults().isEmpty()) {
            return preSpot.defaults().getFirst();
        }
        Vec3 square = KuudraConstants.resolveGroupTarget(KuudraConstants.GROUP_SQUARE, playerPos);
        return square == null ? null : BlockPos.containing(square.x, Math.floor(square.y), square.z);
    }

    private static SafeBlockResult solveSafeBlock(
            ClientLevel level,
            Vec3 originEye,
            BlockPos destination,
            KuudraTentacleTracker.TentacleSnapshot snapshot,
            double safetyMargin,
            double maxRange,
            int searchRadius
    ) {
        double maxRangeSq = maxRange * maxRange;
        double dangerRadius = KuudraConstants.TENTACLE_DANGER_RADIUS + safetyMargin;
        double dangerRadiusSq = dangerRadius * dangerRadius;

        if (!isInsideDangerSphere(destination, snapshot, dangerRadiusSq)
                && isValidEtherwarpBlock(level, destination, originEye, maxRangeSq)) {
            return new SafeBlockResult(destination, false, 0.0);
        }

        BlockPos bestPos = null;
        double bestDistSq = Double.MAX_VALUE;
        BlockPos.MutableBlockPos candidate = new BlockPos.MutableBlockPos();

        for (int radius = 1; radius <= searchRadius; radius++) {
            if (bestPos != null && (radius * radius) > bestDistSq) {
                break;
            }
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.abs(dx) != radius && Math.abs(dz) != radius) continue;
                    for (int dy = -VERTICAL_SEARCH_RADIUS; dy <= VERTICAL_SEARCH_RADIUS; dy++) {
                        double distSq = dx * dx + dy * dy + dz * dz;
                        if (distSq >= bestDistSq) continue;
                        candidate.set(destination.getX() + dx, destination.getY() + dy, destination.getZ() + dz);
                        if (isInsideDangerSphere(candidate, snapshot, dangerRadiusSq)) continue;
                        if (!isValidEtherwarpBlock(level, candidate, originEye, maxRangeSq)) continue;
                        bestDistSq = distSq;
                        bestPos = candidate.immutable();
                    }
                }
            }
        }

        if (bestPos == null) {
            return null;
        }
        return new SafeBlockResult(bestPos, true, bestDistSq);
    }

    public static boolean isInsideDangerSphere(
            BlockPos pos,
            KuudraTentacleTracker.TentacleSnapshot snapshot,
            double dangerRadiusSq
    ) {
        double x = pos.getX() + 0.5;
        double y = pos.getY() + 1.0;
        double z = pos.getZ() + 0.5;
        double dy = y - KuudraConstants.TENTACLE_DANGER_Y;
        double dySq = dy * dy;
        if (dySq > dangerRadiusSq) return false;
        for (KuudraTentacleTracker.TentacleCenter center : snapshot.centers()) {
            double dx = x - center.x();
            double dz = z - center.z();
            if (dx * dx + dySq + dz * dz <= dangerRadiusSq) {
                return true;
            }
        }
        return false;
    }

    public static boolean isValidEtherwarpBlock(
            ClientLevel level,
            BlockPos floorPos,
            Vec3 originEye,
            double maxRangeSq
    ) {
        if (distanceToBlockTopSq(originEye, floorPos) > maxRangeSq) return false;

        BlockState floor = level.getBlockState(floorPos);
        if (!isSolidEtherwarpFloor(level, floorPos, floor)) return false;

        BlockPos feet = floorPos.above();
        BlockPos head = floorPos.above(2);
        return isPassableAirSpace(level, feet) && isPassableAirSpace(level, head);
    }

    private static boolean isSolidEtherwarpFloor(ClientLevel level, BlockPos pos, BlockState state) {
        if (state.isAir()) return false;
        if (!state.getFluidState().isEmpty()) return false;
        if (state.is(Blocks.LAVA)
                || state.is(Blocks.WATER)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)) {
            return false;
        }
        return !state.getCollisionShape(level, pos).isEmpty();
    }

    private static boolean isPassableAirSpace(ClientLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        if (!state.getFluidState().isEmpty()) return false;
        if (state.is(Blocks.LAVA)
                || state.is(Blocks.WATER)
                || state.is(Blocks.FIRE)
                || state.is(Blocks.SOUL_FIRE)) {
            return false;
        }
        return state.isAir() || state.getCollisionShape(level, pos).isEmpty();
    }

    private static double distanceSqXZ(Vec3 a, Vec3 b) {
        double dx = a.x - b.x;
        double dz = a.z - b.z;
        return dx * dx + dz * dz;
    }

    private static double distanceToBlockTopSq(Vec3 eye, BlockPos pos) {
        double dx = (pos.getX() + 0.5) - eye.x;
        double dy = (pos.getY() + 1.0) - eye.y;
        double dz = (pos.getZ() + 0.5) - eye.z;
        return dx * dx + dy * dy + dz * dz;
    }

    private record DestinationResolution(
            KuudraConstants.SupplySpot spot,
            KuudraConstants.PreSpotDef preSpot,
            BlockPos destinationBlock
    ) {}

    private record SafeBlockResult(BlockPos block, boolean isFallback, double distanceToDesiredSq) {}

    private record CacheKey(
            BlockPos pearlOriginBlock,
            BlockPos destinationBlock,
            long tentacleVersion,
            long safetyMarginBits,
            long maxRangeBits,
            int searchRadius
    ) {}

    public record StatusSnapshot(
            KuudraConstants.SupplySpot spot,
            BlockPos destinationBlock,
            BlockPos resolvedBlock,
            Vec3 pearlLanding,
            boolean fallbackUsed
    ) {}

    public record SolvedTarget(
            BlockPos resolvedBlock,
            BlockPos destinationBlock,
            Vec3 pearlLanding,
            Vec3 preLookPoint,
            boolean isFallback,
            double distanceToDesiredSq
    ) {}
}
