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
 * pearl landing origin (or the player's captured actual landing / live thrown pearl).
 *
 * <p>1) Resolves the real destination block and runs the 3D tentacle sphere check
 *    and etherwarp block-legality ring search on that real block to get {@code resolvedBlock},
 *    preferring the same platform floor ({@code dy = 0}) before checking adjacent heights.
 * <br>2) Determines the post-pearl eye origin from {@code actualLanding} (when captured),
 *    live thrown pearl landing, or the fixed default landing from {@link KuudraConstants#PRE_SPOTS}.
 * <br>3) Computes the exact look vector from that eye origin to the top center of
 *    {@code resolvedBlock} ({@code x + 0.5, y + 1.0, z + 0.5}) and projects a compact aim point
 *    along that exact ray from {@code player.getEyePosition()}, clamped in distance so it stays
 *    cleanly readable without burying inside terrain.
 */
public final class KuudraEtherwarpSolver {
    private static final int VERTICAL_SEARCH_RADIUS = 4;
    private static final int X_CANNON_VERTICAL_SEARCH_RADIUS = 1;
    private static final double STANDING_EYE_HEIGHT = 1.62;
    private static final double LANDED_PROXIMITY_DIST_SQ = 4.0;
    private static final int LANDING_CAPTURE_GRACE_TICKS = 6;
    private static final double LANDING_TELEPORT_MIN_DIST_SQ = 9.0;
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

    // One-shot pearl landing tracking (latched once per thrown pearl entity)
    private static int latchedPearlEntityId = -1;
    private static Vec3 latchedPearlLanding = null;
    private static KuudraConstants.SupplySpot lastActiveSpot = null;
    private static int pendingLandingCaptureTicks = 0;
    private static Vec3 preLandingPlayerPos = null;
    private static Vec3 lastAssumedPearlLanding = null;
    private static Vec3 lastActualLanding = null;
    private static Vec3 lastLandingDelta = null;

    private static volatile SolvedTarget currentTarget = null;
    private static volatile StatusSnapshot statusSnapshot =
            new StatusSnapshot(null, TargetSource.FALLBACK, RenderMode.PRE_LOOK, null, null, null, null, null, null, null, false);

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
        latchedPearlEntityId = -1;
        latchedPearlLanding = null;
        lastActiveSpot = null;
        pendingLandingCaptureTicks = 0;
        preLandingPlayerPos = null;
        lastAssumedPearlLanding = null;
        lastActualLanding = null;
        lastLandingDelta = null;
        currentTarget = null;
        statusSnapshot = new StatusSnapshot(null, TargetSource.FALLBACK, RenderMode.PRE_LOOK, null, null, null, null, null, null, null, false);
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
            latchedPearlEntityId = -1;
            latchedPearlLanding = null;
            lastActiveSpot = null;
            pendingLandingCaptureTicks = 0;
            preLandingPlayerPos = null;
            currentTarget = null;
            statusSnapshot = new StatusSnapshot(
                    null, TargetSource.FALLBACK, RenderMode.PRE_LOOK, null, null,
                    latchedPearlLanding, lastAssumedPearlLanding, lastActualLanding, lastLandingDelta, null, false);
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
            statusSnapshot = new StatusSnapshot(
                    null, TargetSource.FALLBACK, RenderMode.PRE_LOOK, null, null,
                    latchedPearlLanding, lastAssumedPearlLanding, lastActualLanding, lastLandingDelta, null, false);
            return;
        }

        // Clear any latched pearl if the active spot changed.
        if (lastActiveSpot != null && lastActiveSpot != resolution.spot()) {
            latchedPearlEntityId = -1;
            latchedPearlLanding = null;
        }
        lastActiveSpot = resolution.spot();

        // Latch pearl landing ONCE per thrown pearl entity; never re-simulate every tick while it falls.
        updatePearlLatchAndCapture(level, player, playerPos, resolution.preSpot());

        Vec3 fixedLanding = fixedDefaultPearlLanding(resolution.preSpot());
        Vec3 assumedLanding = latchedPearlLanding != null
                ? latchedPearlLanding
                : (lastAssumedPearlLanding != null ? lastAssumedPearlLanding : fixedLanding);
        Vec3 effectiveLanding = latchedPearlLanding != null
                ? latchedPearlLanding
                : (lastActualLanding != null ? lastActualLanding : fixedLanding);

        Vec3 originEye = effectiveLanding == null
                ? playerEye
                : new Vec3(effectiveLanding.x, effectiveLanding.y + STANDING_EYE_HEIGHT, effectiveLanding.z);

        BlockPos destinationBlock = resolution.destinationBlock();
        KuudraTentacleTracker.TentacleSnapshot snapshot = KuudraTentacleTracker.snapshot();
        BlockPos originBlock = BlockPos.containing(originEye);
        double safetyMargin = Math.max(0.0, SudConfig.etherwarpSafetyMargin);
        double maxRange = Math.max(1.0, SudConfig.etherwarpMaxRange);
        int searchRadius = Math.max(1, Math.min(32, SudConfig.etherwarpSearchRadius));
        int maxVerticalRadius = resolution.spot() == KuudraConstants.SupplySpot.X_CANNON
                ? X_CANNON_VERTICAL_SEARCH_RADIUS
                : VERTICAL_SEARCH_RADIUS;

        CacheKey key = new CacheKey(
                originBlock,
                destinationBlock,
                snapshot.version(),
                Double.doubleToLongBits(safetyMargin),
                Double.doubleToLongBits(maxRange),
                searchRadius,
                maxVerticalRadius
        );
        if (!key.equals(lastCacheKey)) {
            SafeBlockResult safe = solveSafeBlock(
                    level,
                    originEye,
                    destinationBlock,
                    snapshot,
                    safetyMargin,
                    maxRange,
                    searchRadius,
                    maxVerticalRadius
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
                    resolution.baseSource(),
                    RenderMode.PRE_LOOK,
                    destinationBlock,
                    null,
                    latchedPearlLanding,
                    assumedLanding,
                    lastActualLanding,
                    lastLandingDelta,
                    null,
                    false
            );
            return;
        }

        Vec3 targetTopCenter = new Vec3(
                cachedResolvedBlock.getX() + 0.5,
                cachedResolvedBlock.getY() + 1.0,
                cachedResolvedBlock.getZ() + 0.5
        );
        // Switch cleanly to the real resolvedBlock once landed or within ~2 blocks of latchedPearlLanding.
        Vec3 proximityAnchor = latchedPearlLanding != null ? latchedPearlLanding : effectiveLanding;
        boolean nearLanding = proximityAnchor != null
                && playerPos.distanceToSqr(proximityAnchor) <= LANDED_PROXIMITY_DIST_SQ;
        RenderMode mode = (latchedPearlEntityId == -1 && (lastActualLanding != null || nearLanding))
                ? RenderMode.LANDED_TARGET
                : RenderMode.PRE_LOOK;

        Vec3 projectedWaypoint;
        if (mode == RenderMode.LANDED_TARGET) {
            projectedWaypoint = targetTopCenter;
        } else {
            // Exact post-pearl look direction at the full landing-to-target distance (smaller, more precise).
            Vec3 lookOffset = targetTopCenter.subtract(originEye);
            projectedWaypoint = lookOffset.lengthSqr() > 1e-8
                    ? playerEye.add(lookOffset)
                    : targetTopCenter;
        }

        TargetSource finalSource = cachedFallback ? TargetSource.FALLBACK : resolution.baseSource();
        currentTarget = new SolvedTarget(
                mode,
                cachedResolvedBlock,
                destinationBlock,
                effectiveLanding,
                projectedWaypoint,
                cachedFallback,
                cachedDistToDesiredSq
        );
        statusSnapshot = new StatusSnapshot(
                resolution.spot(),
                finalSource,
                mode,
                destinationBlock,
                cachedResolvedBlock,
                latchedPearlLanding,
                assumedLanding,
                lastActualLanding,
                lastLandingDelta,
                projectedWaypoint,
                cachedFallback
        );
    }

    private static void updatePearlLatchAndCapture(
            ClientLevel level,
            LocalPlayer player,
            Vec3 playerPos,
            KuudraConstants.PreSpotDef activePreSpot
    ) {
        ThrownEnderpearl activePearl = findOwnedThrownPearl(level, player);
        if (activePearl != null) {
            boolean isNewPearl = activePearl.getId() != latchedPearlEntityId;
            if (isNewPearl) {
                latchedPearlEntityId = activePearl.getId();
                lastActualLanding = null;
                lastLandingDelta = null;
                preLandingPlayerPos = playerPos;
                pendingLandingCaptureTicks = 0;
            }
            // Refine the thrown pearl landing from its live position/velocity while in flight
            // so initial spawn-tick motion latency doesn't leave the landing permanently offset.
            // While holding a pearl before throwing, activePearl is null so fixedDefaultPearlLanding is used.
            Vec3 simulated = simulatePearlFlight(level, activePearl);
            if (simulated != null) {
                latchedPearlLanding = simulated;
                lastAssumedPearlLanding = simulated;
            } else if (isNewPearl) {
                latchedPearlLanding = null;
                lastAssumedPearlLanding = fixedDefaultPearlLanding(activePreSpot);
            }
            return;
        }

        if (latchedPearlEntityId != -1) {
            latchedPearlEntityId = -1;
            pendingLandingCaptureTicks = LANDING_CAPTURE_GRACE_TICKS;
            if (lastAssumedPearlLanding == null) {
                lastAssumedPearlLanding = fixedDefaultPearlLanding(activePreSpot);
            }
        }

        if (pendingLandingCaptureTicks > 0) {
            pendingLandingCaptureTicks--;
            boolean movedSignificantly = preLandingPlayerPos != null
                    && playerPos.distanceToSqr(preLandingPlayerPos) >= LANDING_TELEPORT_MIN_DIST_SQ;
            if (movedSignificantly || pendingLandingCaptureTicks == 0) {
                lastActualLanding = playerPos;
                // Keep latchedPearlLanding aligned with the final settled landing position.
                latchedPearlLanding = playerPos;
                lastLandingDelta = lastAssumedPearlLanding == null
                        ? null
                        : lastActualLanding.subtract(lastAssumedPearlLanding);
                pendingLandingCaptureTicks = 0;
                if (SudConfig.debugChat) {
                    player.sendSystemMessage(Component.literal(
                            "§6SudAddons§7: Pearl landed — assumed=(" + fmt(lastAssumedPearlLanding)
                                    + "), actual=(" + fmt(lastActualLanding)
                                    + "), delta=(" + fmt(lastLandingDelta) + ")"));
                }
            }
        }
    }

    private static ThrownEnderpearl findOwnedThrownPearl(ClientLevel level, LocalPlayer player) {
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof ThrownEnderpearl pearl && pearl.getOwner() == player) {
                return pearl;
            }
        }
        return null;
    }

    private static DestinationResolution resolveDestination(Vec3 playerPos) {
        String configured = SudConfig.kuudraPreSpot == null
                ? "AUTO"
                : SudConfig.kuudraPreSpot.trim().toUpperCase(Locale.ROOT);
        boolean hasOverride = !"AUTO".equals(configured);

        KuudraConstants.PreSpotDef activePreSpot = findNearestPreSpotInRange(playerPos);
        KuudraConstants.SupplySpot spot = null;
        TargetSource baseSource = TargetSource.FALLBACK;
        if (hasOverride) {
            KuudraConstants.SupplySpot parsed = KuudraConstants.SupplySpot.parse(configured);
            if (parsed != null && !MISSING_SPOTS.contains(parsed)) {
                spot = parsed;
                baseSource = TargetSource.CONFIG;
                KuudraConstants.PreSpotDef overridePre = KuudraConstants.findPreSpot(parsed);
                if (overridePre != null) {
                    activePreSpot = overridePre;
                }
            }
        }

        if (spot == null) {
            if (activePreSpot != null) {
                spot = activePreSpot.spot();
                baseSource = TargetSource.PRE_SPOT;
            } else {
                spot = KuudraConstants.SupplySpot.EQUALS;
                activePreSpot = KuudraConstants.findPreSpot(KuudraConstants.SupplySpot.EQUALS);
                baseSource = TargetSource.FALLBACK;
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
        return new DestinationResolution(spot, baseSource, activePreSpot, destinationBlock);
    }

    private static Vec3 fixedDefaultPearlLanding(KuudraConstants.PreSpotDef activePreSpot) {
        KuudraConstants.PreSpotDef preSpot = activePreSpot != null
                ? activePreSpot
                : KuudraConstants.findPreSpot(KuudraConstants.SupplySpot.EQUALS);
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

    private static Vec3 simulatePearlFlight(ClientLevel level, ThrownEnderpearl pearl) {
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

    /**
     * Checks the destination block first, then searches outward preferring the exact platform
     * floor ({@code dy = 0}) before expanding to adjacent vertical offsets.
     */
    private static SafeBlockResult solveSafeBlock(
            ClientLevel level,
            Vec3 originEye,
            BlockPos destination,
            KuudraTentacleTracker.TentacleSnapshot snapshot,
            double safetyMargin,
            double maxRange,
            int searchRadius,
            int maxVerticalRadius
    ) {
        double maxRangeSq = maxRange * maxRange;
        double dangerRadius = KuudraConstants.TENTACLE_DANGER_RADIUS + safetyMargin;
        double dangerRadiusSq = dangerRadius * dangerRadius;

        if (!isInsideDangerSphere(destination, snapshot, dangerRadiusSq)
                && isValidEtherwarpBlock(level, destination, originEye, maxRangeSq)) {
            return new SafeBlockResult(destination, false, 0.0);
        }

        // First pass: stay strictly on the same platform floor (dy = 0).
        SafeBlockResult sameFloor = searchRing(
                level, originEye, destination, snapshot, dangerRadiusSq, maxRangeSq, searchRadius, 0);
        if (sameFloor != null) {
            return sameFloor;
        }

        // Second pass: expand vertically within maxVerticalRadius (capped to ±1 for X Cannon).
        if (maxVerticalRadius <= 0) {
            return null;
        }
        return searchRing(
                level, originEye, destination, snapshot, dangerRadiusSq, maxRangeSq, searchRadius, maxVerticalRadius);
    }

    private static SafeBlockResult searchRing(
            ClientLevel level,
            Vec3 originEye,
            BlockPos destination,
            KuudraTentacleTracker.TentacleSnapshot snapshot,
            double dangerRadiusSq,
            double maxRangeSq,
            int searchRadius,
            int verticalRadius
    ) {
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
                    for (int dy = -verticalRadius; dy <= verticalRadius; dy++) {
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

        return bestPos == null ? null : new SafeBlockResult(bestPos, true, bestDistSq);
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

    public static String fmt(Vec3 vec) {
        if (vec == null) return "none";
        return String.format(Locale.US, "%.2f, %.2f, %.2f", vec.x, vec.y, vec.z);
    }

    public enum RenderMode {
        PRE_LOOK,
        LANDED_TARGET
    }

    public enum TargetSource {
        CONFIG,
        PRE_SPOT,
        CLUSTER,
        FALLBACK
    }

    private record DestinationResolution(
            KuudraConstants.SupplySpot spot,
            TargetSource baseSource,
            KuudraConstants.PreSpotDef preSpot,
            BlockPos destinationBlock
    ) {}

    private record SafeBlockResult(BlockPos block, boolean isFallback, double distanceToDesiredSq) {}

    private record CacheKey(
            BlockPos originBlock,
            BlockPos destinationBlock,
            long tentacleVersion,
            long safetyMarginBits,
            long maxRangeBits,
            int searchRadius,
            int maxVerticalRadius
    ) {}

    public record StatusSnapshot(
            KuudraConstants.SupplySpot spot,
            TargetSource targetSource,
            RenderMode mode,
            BlockPos destinationBlock,
            BlockPos resolvedBlock,
            Vec3 latchedPearlLanding,
            Vec3 assumedPearlLanding,
            Vec3 actualLanding,
            Vec3 delta,
            Vec3 projectedWaypoint,
            boolean fallbackUsed
    ) {}

    public record SolvedTarget(
            RenderMode mode,
            BlockPos resolvedBlock,
            BlockPos destinationBlock,
            Vec3 pearlLanding,
            Vec3 projectedWaypoint,
            boolean isFallback,
            double distanceToDesiredSq
    ) {}
}
