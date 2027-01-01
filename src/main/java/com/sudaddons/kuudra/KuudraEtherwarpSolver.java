package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Data-driven Kuudra etherwarp pre-look and landed-target solver.
 *
 * <p>Only publishes a target once resolved from live supply clusters (excluding
 * {@link #MISSING_SPOTS} from chat callouts), using static {@link KuudraConstants#SUPPLY_GROUPS}
 * only as a tiebreaker when matching a live cluster. Clears and suppresses the waypoint
 * once the player (or landed pearl position) arrives within {@link #ARRIVAL_RANGE_XZ} XZ and
 * {@link #ARRIVAL_RANGE_Y} Y of {@code resolvedBlock}.
 */
public final class KuudraEtherwarpSolver {
    private static final int VERTICAL_SEARCH_RADIUS = 4;
    private static final int X_CANNON_VERTICAL_SEARCH_RADIUS = 1;
    private static final double STANDING_EYE_HEIGHT = 1.62;
    private static final double LANDED_PROXIMITY_DIST_SQ = 4.0;
    private static final double ARRIVAL_RANGE_XZ = 2.5;
    private static final double ARRIVAL_RANGE_XZ_SQ = ARRIVAL_RANGE_XZ * ARRIVAL_RANGE_XZ;
    private static final double ARRIVAL_RANGE_Y = 2.0;
    private static final double CLUSTER_MERGE_RANGE_SQ = 16.0;
    private static final double SAME_SUPPLY_TOLERANCE_SQ = 4.0;
    // Exclude center-platform drop-off pile holograms (outer supply crates sit well outside r=22).
    private static final double MIN_SUPPLY_CENTER_DIST_SQ = 22.0 * 22.0;
    private static final int LANDING_CAPTURE_GRACE_TICKS = 6;
    private static final double LANDING_TELEPORT_MIN_DIST_SQ = 9.0;
    private static final Pattern NO_PRE_PATTERN = Pattern.compile(
            "\\bno\\s+(triangle|tri|equals|eq|=|slash|/|x\\s*cannon|xcannon|cannon|x|shop|square|sq)(?![A-Za-z0-9_])",
            Pattern.CASE_INSENSITIVE
    );

    private static final Set<KuudraConstants.SupplySpot> MISSING_SPOTS =
            EnumSet.noneOf(KuudraConstants.SupplySpot.class);
    private static KuudraConstants.SupplySpot assignedPreSpot = null;
    private static CacheKey lastCacheKey = null;
    private static BlockPos cachedResolvedBlock = null;
    private static boolean cachedFallback = false;
    private static double cachedDistToDesiredSq = 0.0;
    private static BlockPos suppressedSupplyBlock = null;

    // Live thrown pearl landing tracking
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
            new StatusSnapshot(null, null, Set.of(), TargetSource.CLUSTER, RenderMode.PRE_LOOK, "idle", null, null, null, null, null, null, null, false);

    private KuudraEtherwarpSolver() {}

    public static SolvedTarget getCurrentTarget() {
        return currentTarget;
    }

    public static StatusSnapshot getStatusSnapshot() {
        return statusSnapshot;
    }

    public static void reset() {
        MISSING_SPOTS.clear();
        assignedPreSpot = null;
        lastCacheKey = null;
        cachedResolvedBlock = null;
        cachedFallback = false;
        cachedDistToDesiredSq = 0.0;
        suppressedSupplyBlock = null;
        latchedPearlEntityId = -1;
        latchedPearlLanding = null;
        lastActiveSpot = null;
        pendingLandingCaptureTicks = 0;
        preLandingPlayerPos = null;
        lastAssumedPearlLanding = null;
        lastActualLanding = null;
        lastLandingDelta = null;
        currentTarget = null;
        statusSnapshot = new StatusSnapshot(
                null, null, Set.of(), TargetSource.CLUSTER, RenderMode.PRE_LOOK, "reset", null, null, null, null, null, null, null, false);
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
            String reason = !SudConfig.etherwarpPreLookEnabled
                    ? "disabled"
                    : (!KuudraPhaseTracker.isTentaclePhaseActive() ? "no_phase" : "no_client");
            clearActiveTarget();
            assignedPreSpot = null;
            latchedPearlEntityId = -1;
            latchedPearlLanding = null;
            lastActiveSpot = null;
            suppressedSupplyBlock = null;
            pendingLandingCaptureTicks = 0;
            preLandingPlayerPos = null;
            statusSnapshot = new StatusSnapshot(
                    null, null, missingSnapshot(), TargetSource.CLUSTER, RenderMode.PRE_LOOK, reason, null, null,
                    latchedPearlLanding, lastAssumedPearlLanding, lastActualLanding, lastLandingDelta, null, false);
            return;
        }

        ClientLevel level = client.level;
        LocalPlayer player = client.player;
        Vec3 playerPos = player.position();
        Vec3 playerEye = player.getEyePosition();

        // Latch the player's starting pre-spot once near a PRE_SPOT (even if No <pre> is called).
        if (assignedPreSpot == null) {
            KuudraConstants.PreSpotDef initialPre = findNearestPreSpotForAssignment(playerPos);
            if (initialPre != null) {
                assignedPreSpot = initialPre.spot();
            }
        }

        DestinationResolution resolution = resolveDestinationFromLiveState(level, playerPos);
        if (resolution == null) {
            clearActiveTarget();
            statusSnapshot = new StatusSnapshot(
                    null, assignedPreSpot, missingSnapshot(), TargetSource.CLUSTER, RenderMode.PRE_LOOK, "no_live_supplies", null, null,
                    latchedPearlLanding, lastAssumedPearlLanding, lastActualLanding, lastLandingDelta, null, false);
            return;
        }

        BlockPos destinationBlock = resolution.destinationBlock();

        // Clear suppression if the active supply cluster moved/changed.
        if (suppressedSupplyBlock != null && !isSameSupplyBlock(destinationBlock, suppressedSupplyBlock)) {
            suppressedSupplyBlock = null;
        }

        // Clear any latched pearl if the active spot changed.
        if (lastActiveSpot != null && lastActiveSpot != resolution.spot()) {
            latchedPearlEntityId = -1;
            latchedPearlLanding = null;
        }
        lastActiveSpot = resolution.spot();

        // Refine thrown pearl landing from live trajectory while in flight;
        // before throwing, use fixed pre-spot landing when in range (no crosshair drift).
        boolean newPearlThrown = updatePearlLatchAndCapture(level, player, playerPos, resolution.preSpot());
        if (newPearlThrown) {
            suppressedSupplyBlock = null;
        }

        if (suppressedSupplyBlock != null && isSameSupplyBlock(destinationBlock, suppressedSupplyBlock)) {
            clearActiveTarget();
            statusSnapshot = new StatusSnapshot(
                    resolution.spot(), assignedPreSpot, missingSnapshot(), resolution.baseSource(), RenderMode.PRE_LOOK, "arrived_suppressed", destinationBlock, null,
                    latchedPearlLanding, lastAssumedPearlLanding, lastActualLanding, lastLandingDelta, null, false);
            return;
        }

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
                    assignedPreSpot,
                    missingSnapshot(),
                    resolution.baseSource(),
                    RenderMode.PRE_LOOK,
                    "no_safe_block",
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

        // Clear on arrival (player or post-pearl landed position within 2.5 XZ and 2.0 Y).
        if (hasArrived(playerPos, targetTopCenter)
                || (lastActualLanding != null && hasArrived(lastActualLanding, targetTopCenter))) {
            suppressedSupplyBlock = destinationBlock;
            clearActiveTarget();
            statusSnapshot = new StatusSnapshot(
                    resolution.spot(),
                    assignedPreSpot,
                    missingSnapshot(),
                    resolution.baseSource(),
                    RenderMode.LANDED_TARGET,
                    "arrived_suppressed",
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
                resolution.spot(),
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
                assignedPreSpot,
                missingSnapshot(),
                finalSource,
                mode,
                "ok",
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

    private static void clearActiveTarget() {
        lastCacheKey = null;
        cachedResolvedBlock = null;
        cachedFallback = false;
        cachedDistToDesiredSq = 0.0;
        currentTarget = null;
    }

    private static boolean hasArrived(Vec3 pos, Vec3 targetTopCenter) {
        double dx = pos.x - targetTopCenter.x;
        double dz = pos.z - targetTopCenter.z;
        double dy = Math.abs(pos.y - targetTopCenter.y);
        return (dx * dx + dz * dz) <= ARRIVAL_RANGE_XZ_SQ && dy <= ARRIVAL_RANGE_Y;
    }

    private static boolean isSameSupplyBlock(BlockPos a, BlockPos b) {
        double dx = a.getX() - b.getX();
        double dy = a.getY() - b.getY();
        double dz = a.getZ() - b.getZ();
        return (dx * dx + dy * dy + dz * dz) <= SAME_SUPPLY_TOLERANCE_SQ;
    }

    /**
     * Resolves a destination strictly from live supply clusters in the arena, excluding
     * any cluster near a {@link #MISSING_SPOTS} entry. Static {@link KuudraConstants#SUPPLY_GROUPS}
     * coordinates are used only as a tiebreaker/snap for a detected live cluster, never standalone.
     */
    private static DestinationResolution resolveDestinationFromLiveState(
            ClientLevel level,
            Vec3 playerPos
    ) {
        List<Vec3> clusters = detectLiveSupplyClusters(level);

        String configured = SudConfig.kuudraPreSpot == null
                ? "AUTO"
                : SudConfig.kuudraPreSpot.trim().toUpperCase(Locale.ROOT);
        boolean hasOverride = !"AUTO".equals(configured);

        KuudraConstants.PreSpotDef nearestPreSpot = findNearestPreSpotInRange(playerPos);
        if (hasOverride) {
            KuudraConstants.SupplySpot overrideSpot = KuudraConstants.SupplySpot.parse(configured);
            if (overrideSpot == null || MISSING_SPOTS.contains(overrideSpot)) {
                return null;
            }
            Vec3 matched = clusters.isEmpty() ? null : findClusterForSpot(clusters, overrideSpot);
            Vec3 snapped;
            if (matched != null) {
                snapped = snapToGroupTiebreaker(overrideSpot, matched);
            } else {
                // Explicit /sud etherwarp spot override stays visible before supplies spawn / in offline testing.
                snapped = explicitSpotDestination(overrideSpot, playerPos);
                if (snapped == null) return null;
            }
            KuudraConstants.PreSpotDef overridePre = KuudraConstants.findPreSpot(overrideSpot);
            return new DestinationResolution(
                    overrideSpot,
                    TargetSource.CONFIG,
                    overridePre != null ? overridePre : nearestPreSpot,
                    BlockPos.containing(snapped.x, Math.floor(snapped.y), snapped.z)
            );
        }

        if (clusters.isEmpty()) {
            return null;
        }

        // Keep the locked spot while a pearl is in flight or just landed so flying past the center
        // never flips the target (e.g. from Square to X Cannon / Shop).
        Vec3 bestCluster = null;
        KuudraConstants.SupplySpot bestSpot = null;
        boolean matchedSecondRole = false;
        if (lastActiveSpot != null
                && !MISSING_SPOTS.contains(lastActiveSpot)
                && (latchedPearlEntityId != -1 || lastActualLanding != null)) {
            Vec3 lockedMatch = findClusterForSpot(clusters, lastActiveSpot);
            if (lockedMatch != null) {
                bestCluster = lockedMatch;
                bestSpot = lastActiveSpot;
            }
        }

        // AUTO: prioritize the standard second-crate role for the player's assigned pre-spot,
        // taking MISSING_SPOTS (No <pre> callouts) into account.
        if (bestCluster == null && assignedPreSpot != null) {
            List<KuudraConstants.SupplySpot> rolePriorities =
                    KuudraConstants.resolveSecondCratePriorities(assignedPreSpot, MISSING_SPOTS);
            for (KuudraConstants.SupplySpot roleSpot : rolePriorities) {
                if (MISSING_SPOTS.contains(roleSpot)) continue;
                Vec3 roleCluster = findClusterForSpot(clusters, roleSpot);
                if (roleCluster != null) {
                    bestCluster = roleCluster;
                    bestSpot = roleSpot;
                    matchedSecondRole = true;
                    break;
                }
            }
        }

        // Fallback when assigned second crate isn't present/already cleared: pick the best valid
        // live cluster not matching a missing spot.
        if (bestCluster == null) {
            boolean bestMatchedGroup = false;
            double bestDistSq = Double.MAX_VALUE;

            for (Vec3 cluster : clusters) {
                KuudraConstants.SupplySpot matchedSpot = matchClosestSpot(cluster);
                if (matchedSpot != null && MISSING_SPOTS.contains(matchedSpot)) {
                    continue;
                }
                boolean isGroupMatch = matchedSpot != null && isGroupSpot(matchedSpot);
                double distSq = distanceSqXZ(playerPos, cluster);
                boolean better = (isGroupMatch && !bestMatchedGroup)
                        || (isGroupMatch == bestMatchedGroup && distSq < bestDistSq);
                if (better) {
                    bestCluster = cluster;
                    bestSpot = matchedSpot;
                    bestMatchedGroup = isGroupMatch;
                    bestDistSq = distSq;
                }
            }
        }

        if (bestCluster == null) {
            return null;
        }

        Vec3 targetPos = bestSpot != null ? snapToGroupTiebreaker(bestSpot, bestCluster) : bestCluster;
        KuudraConstants.PreSpotDef assignedPreDef = KuudraConstants.findPreSpot(assignedPreSpot);
        KuudraConstants.PreSpotDef preSpot = assignedPreDef != null
                ? assignedPreDef
                : (bestSpot != null ? KuudraConstants.findPreSpot(bestSpot) : nearestPreSpot);
        TargetSource source;
        if (matchedSecondRole) {
            source = TargetSource.SECOND_ROLE;
        } else if (preSpot != null && nearestPreSpot != null
                && preSpot.spot() == nearestPreSpot.spot()) {
            source = TargetSource.PRE_SPOT;
        } else {
            source = TargetSource.CLUSTER;
        }
        return new DestinationResolution(
                bestSpot,
                source,
                preSpot != null ? preSpot : nearestPreSpot,
                BlockPos.containing(targetPos.x, Math.floor(targetPos.y), targetPos.z)
        );
    }

    private static List<Vec3> detectLiveSupplyClusters(ClientLevel level) {
        List<Vec3> rawPositions = new ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof ArmorStand stand) || !stand.hasCustomName()) continue;
            Component customName = stand.getCustomName();
            if (customName == null) continue;
            String plain = KuudraPhaseTracker.stripFormatting(customName.getString())
                    .trim()
                    .toLowerCase(Locale.ROOT);
            if (plain.contains("received")
                    || plain.contains("progress")
                    || plain.contains("%")
                    || plain.contains("place")
                    || plain.contains("put")
                    || plain.contains("bring")
                    || plain.contains("drop")) continue;
            if (!plain.contains("supplies")
                    && !plain.contains("supply")
                    && !plain.contains("click to pick up")
                    && !plain.contains("crate")) continue;
            // Ignore inner center-platform drop-off pile labels.
            double dx = stand.getX() - KuudraConstants.ARENA_CENTER_X;
            double dz = stand.getZ() - KuudraConstants.ARENA_CENTER_Z;
            if (dx * dx + dz * dz < MIN_SUPPLY_CENTER_DIST_SQ) continue;
            rawPositions.add(stand.position());
        }
        if (rawPositions.isEmpty()) {
            return List.of();
        }

        boolean[] visited = new boolean[rawPositions.size()];
        List<Vec3> clusters = new ArrayList<>();
        for (int i = 0; i < rawPositions.size(); i++) {
            if (visited[i]) continue;
            visited[i] = true;
            Vec3 seed = rawPositions.get(i);
            double sumX = seed.x;
            double sumY = seed.y;
            double sumZ = seed.z;
            int count = 1;
            for (int j = i + 1; j < rawPositions.size(); j++) {
                if (visited[j]) continue;
                Vec3 other = rawPositions.get(j);
                if (distanceSqXZ(seed, other) <= CLUSTER_MERGE_RANGE_SQ) {
                    visited[j] = true;
                    sumX += other.x;
                    sumY += other.y;
                    sumZ += other.z;
                    count++;
                }
            }
            clusters.add(new Vec3(sumX / count, Math.floor(sumY / count) - 1.0, sumZ / count));
        }
        return clusters;
    }

    private static Vec3 findClusterForSpot(List<Vec3> clusters, KuudraConstants.SupplySpot spot) {
        Vec3 best = null;
        double bestDistSq = KuudraConstants.SUPPLY_MATCH_RANGE_SQ;
        for (Vec3 cluster : clusters) {
            for (KuudraConstants.SupplyGroup group : KuudraConstants.SUPPLY_GROUPS) {
                if (group.spot() != spot) continue;
                for (Vec3 pos : group.positions()) {
                    double distSq = distanceSqXZ(cluster, pos);
                    if (distSq <= bestDistSq) {
                        bestDistSq = distSq;
                        best = cluster;
                    }
                }
            }
            KuudraConstants.PreSpotDef preSpot = KuudraConstants.findPreSpot(spot);
            if (preSpot != null) {
                double distSq = distanceSqXZ(cluster, preSpot.pos());
                if (distSq <= bestDistSq) {
                    bestDistSq = distSq;
                    best = cluster;
                }
            }
        }
        return best;
    }

    private static KuudraConstants.SupplySpot matchClosestSpot(Vec3 cluster) {
        KuudraConstants.SupplySpot best = null;
        double bestDistSq = KuudraConstants.SUPPLY_MATCH_RANGE_SQ;
        for (KuudraConstants.SupplyGroup group : KuudraConstants.SUPPLY_GROUPS) {
            for (Vec3 pos : group.positions()) {
                double distSq = distanceSqXZ(cluster, pos);
                if (distSq <= bestDistSq) {
                    bestDistSq = distSq;
                    best = group.spot();
                }
            }
        }
        for (KuudraConstants.PreSpotDef preSpot : KuudraConstants.PRE_SPOTS) {
            double distSq = distanceSqXZ(cluster, preSpot.pos());
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                best = preSpot.spot();
            }
        }
        return best;
    }

    private static boolean isGroupSpot(KuudraConstants.SupplySpot spot) {
        for (KuudraConstants.SupplyGroup group : KuudraConstants.SUPPLY_GROUPS) {
            if (group.spot() == spot) return true;
        }
        return false;
    }

    private static Vec3 snapToGroupTiebreaker(KuudraConstants.SupplySpot spot, Vec3 cluster) {
        for (KuudraConstants.SupplyGroup group : KuudraConstants.SUPPLY_GROUPS) {
            if (group.spot() == spot) {
                Vec3 resolved = KuudraConstants.resolveGroupTarget(group, cluster);
                if (resolved != null) return resolved;
            }
        }
        return cluster;
    }

    private static Vec3 explicitSpotDestination(KuudraConstants.SupplySpot spot, Vec3 playerPos) {
        KuudraConstants.SupplySpot groupSpot = spot == KuudraConstants.SupplySpot.X
                ? KuudraConstants.SupplySpot.X_CANNON
                : spot;
        for (KuudraConstants.SupplyGroup group : KuudraConstants.SUPPLY_GROUPS) {
            if (group.spot() == groupSpot) {
                Vec3 resolved = KuudraConstants.resolveGroupTarget(group, playerPos);
                if (resolved != null) return resolved;
            }
        }
        KuudraConstants.PreSpotDef preSpot = KuudraConstants.findPreSpot(spot);
        if (preSpot != null && !preSpot.defaults().isEmpty()) {
            BlockPos first = preSpot.defaults().getFirst();
            return new Vec3(first.getX() + 0.5, first.getY(), first.getZ() + 0.5);
        }
        return null;
    }

    private static boolean updatePearlLatchAndCapture(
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
            Vec3 simulated = simulatePearlFlight(level, activePearl);
            if (simulated != null) {
                latchedPearlLanding = simulated;
                lastAssumedPearlLanding = simulated;
            } else if (isNewPearl) {
                latchedPearlLanding = null;
                lastAssumedPearlLanding = fixedDefaultPearlLanding(activePreSpot);
            }
            return isNewPearl;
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
        return false;
    }

    private static ThrownEnderpearl findOwnedThrownPearl(ClientLevel level, LocalPlayer player) {
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof ThrownEnderpearl pearl && pearl.getOwner() == player) {
                return pearl;
            }
        }
        return null;
    }

    private static Vec3 fixedDefaultPearlLanding(KuudraConstants.PreSpotDef activePreSpot) {
        if (activePreSpot != null && !activePreSpot.defaults().isEmpty()) {
            BlockPos landingBlock = activePreSpot.defaults().getFirst();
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

    private static KuudraConstants.PreSpotDef findNearestPreSpotForAssignment(Vec3 playerPos) {
        KuudraConstants.PreSpotDef best = null;
        double bestDistSq = KuudraConstants.PRE_RANGE_SQ;
        for (KuudraConstants.PreSpotDef def : KuudraConstants.PRE_SPOTS) {
            double distSq = distanceSqXZ(playerPos, def.pos());
            if (distSq <= bestDistSq) {
                bestDistSq = distSq;
                best = def;
            }
        }
        return best;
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

    private static Set<KuudraConstants.SupplySpot> missingSnapshot() {
        return MISSING_SPOTS.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(MISSING_SPOTS));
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

        SafeBlockResult sameFloor = searchRing(
                level, originEye, destination, snapshot, dangerRadiusSq, maxRangeSq, searchRadius, 0);
        if (sameFloor != null) {
            return sameFloor;
        }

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
        SECOND_ROLE,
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
            KuudraConstants.SupplySpot assignedPreSpot,
            Set<KuudraConstants.SupplySpot> missingSpots,
            TargetSource targetSource,
            RenderMode mode,
            String reason,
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
            KuudraConstants.SupplySpot spot,
            RenderMode mode,
            BlockPos resolvedBlock,
            BlockPos destinationBlock,
            Vec3 pearlLanding,
            Vec3 projectedWaypoint,
            boolean isFallback,
            double distanceToDesiredSq
    ) {}
}
