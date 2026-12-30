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
import net.minecraft.world.item.Items;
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
 * Resolves the single active Kuudra supply/crate etherwarp target and selects the
 * closest safe, valid etherwarp block outside tracked tentacle danger spheres.
 */
public final class KuudraEtherwarpSolver {
    private static final int VERTICAL_SEARCH_RADIUS = 4;
    private static final Pattern NO_PRE_PATTERN = Pattern.compile(
            "\\bno\\s+(triangle|tri|equals|eq|=|slash|/|x\\s*cannon|xcannon|cannon|x|shop|square|sq)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Set<KuudraConstants.SupplySpot> MISSING_SPOTS =
            EnumSet.noneOf(KuudraConstants.SupplySpot.class);
    private static KuudraConstants.PreSpotDef autoAssignedPreSpot = null;
    private static Vec3 currentPearlDest = null;
    private static CacheKey lastCacheKey = null;
    private static volatile SolvedTarget currentTarget = null;

    private KuudraEtherwarpSolver() {}

    public static SolvedTarget getCurrentTarget() {
        return currentTarget;
    }

    public static Vec3 getCurrentPearlDest() {
        return currentPearlDest;
    }

    public static void reset() {
        MISSING_SPOTS.clear();
        autoAssignedPreSpot = null;
        currentPearlDest = null;
        lastCacheKey = null;
        currentTarget = null;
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
            currentPearlDest = null;
            lastCacheKey = null;
            currentTarget = null;
            return;
        }

        ClientLevel level = client.level;
        LocalPlayer player = client.player;
        PearlProjection pearl = simulatePearlDestination(level, player);
        currentPearlDest = pearl == null ? null : pearl.landing();

        DesiredResolution resolved = resolveDesiredTarget(level, player, pearl);
        if (resolved == null) {
            lastCacheKey = null;
            currentTarget = null;
            return;
        }

        BlockPos desired = resolved.desiredBlock();
        KuudraTentacleTracker.TentacleSnapshot snapshot = KuudraTentacleTracker.snapshot();
        BlockPos playerBlock = player.blockPosition();
        double safetyMargin = Math.max(0.0, SudConfig.etherwarpSafetyMargin);
        double maxRange = Math.max(1.0, SudConfig.etherwarpMaxRange);
        int searchRadius = Math.max(1, Math.min(32, SudConfig.etherwarpSearchRadius));

        CacheKey key = new CacheKey(
                playerBlock,
                desired,
                snapshot.version(),
                Double.doubleToLongBits(safetyMargin),
                Double.doubleToLongBits(maxRange),
                searchRadius
        );
        if (key.equals(lastCacheKey)) {
            return;
        }

        SolvedTarget solved = solveSafeBlock(
                level,
                player.getEyePosition(),
                desired,
                snapshot,
                safetyMargin,
                maxRange,
                searchRadius
        );
        lastCacheKey = key;
        currentTarget = solved;
    }

    /**
     * Resolves the active supply/crate target block using:
     * 1) Active PRE_SPOT defaults / SUPPLY_GROUPS split coordinates
     * 2) Live supply cluster centroid fallback (matched within SUPPLY_MATCH_RANGE)
     *
     * <p>Applies the relative pre-look projection {@code playerPos + (target - pearlDest)}
     * only when the player is within {@link KuudraConstants#PRE_RANGE} of a pre-spot or when
     * {@code pearlDest} is active.
     */
    private static DesiredResolution resolveDesiredTarget(
            ClientLevel level,
            LocalPlayer player,
            PearlProjection pearl
    ) {
        Vec3 playerPos = player.position();
        KuudraConstants.PreSpotDef preSpot = resolveActivePreSpot(playerPos);
        boolean withinPreRange = preSpot != null
                && distanceSqXZ(playerPos, preSpot.pos()) <= KuudraConstants.PRE_RANGE_SQ;

        Vec3 rawTarget = null;
        if (KuudraPhaseTracker.phase() == KuudraPhaseTracker.Phase.SUPPLIES && preSpot != null) {
            Vec3 cluster = findLiveSupplyCluster(level, preSpot.pos(), KuudraConstants.SUPPLY_MATCH_RANGE);
            if (cluster != null) {
                rawTarget = cluster;
            } else {
                rawTarget = selectDefaultTarget(preSpot, player.getEyePosition());
            }
        }

        if (rawTarget == null) {
            rawTarget = resolveGroupOrClusterFallback(level, playerPos);
        }
        if (rawTarget == null) {
            return null;
        }

        // Only apply relative pre-look projection when within PRE_RANGE or when a thrown pearl destination is active.
        Vec3 projectedTarget = rawTarget;
        if (pearl != null && (withinPreRange || pearl.fromThrownPearl())) {
            projectedTarget = playerPos.add(rawTarget.subtract(pearl.landing()));
        }

        BlockPos desiredBlock = BlockPos.containing(
                projectedTarget.x,
                Math.floor(projectedTarget.y),
                projectedTarget.z
        );
        return new DesiredResolution(desiredBlock, rawTarget);
    }

    private static KuudraConstants.PreSpotDef resolveActivePreSpot(Vec3 playerPos) {
        String configured = SudConfig.kuudraPreSpot == null
                ? "AUTO"
                : SudConfig.kuudraPreSpot.trim().toUpperCase(Locale.ROOT);
        if (!"AUTO".equals(configured)) {
            KuudraConstants.SupplySpot parsed = KuudraConstants.SupplySpot.parse(configured);
            KuudraConstants.PreSpotDef def = KuudraConstants.findPreSpot(parsed);
            if (def != null && !MISSING_SPOTS.contains(def.spot())) {
                return def;
            }
        }

        if (autoAssignedPreSpot == null || MISSING_SPOTS.contains(autoAssignedPreSpot.spot())) {
            autoAssignedPreSpot = findNearestPreSpot(playerPos);
        }
        return autoAssignedPreSpot;
    }

    private static KuudraConstants.PreSpotDef findNearestPreSpot(Vec3 playerPos) {
        KuudraConstants.PreSpotDef best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (KuudraConstants.PreSpotDef def : KuudraConstants.PRE_SPOTS) {
            if (MISSING_SPOTS.contains(def.spot())) continue;
            double distSq = distanceSqXZ(playerPos, def.pos());
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = def;
            }
        }
        return best;
    }

    private static Vec3 selectDefaultTarget(KuudraConstants.PreSpotDef preSpot, Vec3 playerEye) {
        if (preSpot.defaults().isEmpty()) return null;
        KuudraTentacleTracker.TentacleSnapshot snapshot = KuudraTentacleTracker.snapshot();
        double dangerRadius = KuudraConstants.TENTACLE_DANGER_RADIUS + Math.max(0.0, SudConfig.etherwarpSafetyMargin);
        double dangerRadiusSq = dangerRadius * dangerRadius;
        double maxRangeSq = Math.max(1.0, SudConfig.etherwarpMaxRange);
        maxRangeSq *= maxRangeSq;

        for (BlockPos candidate : preSpot.defaults()) {
            if (!isInsideDangerSphere(candidate, snapshot, dangerRadiusSq)
                    && distanceToBlockTopSq(playerEye, candidate) <= maxRangeSq) {
                return new Vec3(candidate.getX() + 0.5, candidate.getY(), candidate.getZ() + 0.5);
            }
        }
        BlockPos first = preSpot.defaults().getFirst();
        return new Vec3(first.getX() + 0.5, first.getY(), first.getZ() + 0.5);
    }

    private static Vec3 resolveGroupOrClusterFallback(ClientLevel level, Vec3 playerPos) {
        Vec3 cluster = findLiveSupplyCluster(level, playerPos, Double.MAX_VALUE);
        if (cluster != null) {
            // If the live supply cluster matches one of the configured SUPPLY_GROUPS, snap to its split target.
            for (KuudraConstants.SupplyGroup group : KuudraConstants.SUPPLY_GROUPS) {
                if (MISSING_SPOTS.contains(group.spot())) continue;
                for (Vec3 groupPos : group.positions()) {
                    if (distanceSqXZ(cluster, groupPos) <= KuudraConstants.SUPPLY_MATCH_RANGE_SQ) {
                        return KuudraConstants.resolveGroupTarget(group, cluster);
                    }
                }
            }
            return cluster;
        }
        return null;
    }

    private static Vec3 findLiveSupplyCluster(ClientLevel level, Vec3 reference, double maxDist) {
        List<Vec3> supplyPositions = new ArrayList<>();
        double maxDistSq = maxDist == Double.MAX_VALUE ? Double.MAX_VALUE : maxDist * maxDist;
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof ArmorStand stand) || !stand.hasCustomName()) continue;
            Component customName = stand.getCustomName();
            if (customName == null) continue;
            String plain = KuudraPhaseTracker.stripFormatting(customName.getString())
                    .trim()
                    .toLowerCase(Locale.ROOT);
            if (!plain.contains("supplies") && !plain.contains("click to pick up")) continue;
            if (distanceSqXZ(stand.position(), reference) <= maxDistSq) {
                supplyPositions.add(stand.position());
            }
        }
        if (supplyPositions.isEmpty()) return null;

        double sumX = 0.0;
        double sumY = 0.0;
        double sumZ = 0.0;
        for (Vec3 pos : supplyPositions) {
            sumX += pos.x;
            sumY += pos.y;
            sumZ += pos.z;
        }
        int count = supplyPositions.size();
        return new Vec3(sumX / count, Math.floor(sumY / count) - 1.0, sumZ / count);
    }

    /**
     * Simulates an Ender Pearl landing position using PhantomAddons constants
     * (speed=1.5, drag=0.99, gravity=0.03, maxTicks=120).
     */
    private static PearlProjection simulatePearlDestination(ClientLevel level, LocalPlayer player) {
        Vec3 startPos = null;
        Vec3 velocity = null;
        Entity clipEntity = player;
        boolean fromThrownPearl = false;

        // Prefer a live pearl currently thrown by the player.
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof ThrownEnderpearl pearl && pearl.getOwner() == player) {
                startPos = pearl.position();
                velocity = pearl.getDeltaMovement();
                clipEntity = pearl;
                fromThrownPearl = true;
                break;
            }
        }

        // Otherwise simulate from player look while holding an Ender Pearl.
        if (startPos == null && player.getMainHandItem().is(Items.ENDER_PEARL)) {
            startPos = player.getEyePosition();
            velocity = player.getLookAngle().normalize().scale(KuudraConstants.PEARL_SIM_SPEED);
        }

        if (startPos == null || velocity == null) {
            return null;
        }

        Vec3 pos = startPos;
        Vec3 vel = velocity;
        for (int tick = 0; tick < KuudraConstants.PEARL_SIM_MAX_TICKS; tick++) {
            Vec3 next = pos.add(vel);
            BlockHitResult hit = level.clip(new ClipContext(
                    pos,
                    next,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    clipEntity
            ));
            if (hit.getType() == HitResult.Type.BLOCK) {
                return new PearlProjection(hit.getLocation(), fromThrownPearl);
            }
            pos = next;
            vel = vel.scale(KuudraConstants.PEARL_SIM_DRAG);
            vel = new Vec3(vel.x, vel.y - KuudraConstants.PEARL_SIM_GRAVITY, vel.z);
        }
        return null;
    }

    private static SolvedTarget solveSafeBlock(
            ClientLevel level,
            Vec3 playerEye,
            BlockPos desired,
            KuudraTentacleTracker.TentacleSnapshot snapshot,
            double safetyMargin,
            double maxRange,
            int searchRadius
    ) {
        double maxRangeSq = maxRange * maxRange;
        double dangerRadius = KuudraConstants.TENTACLE_DANGER_RADIUS + safetyMargin;
        double dangerRadiusSq = dangerRadius * dangerRadius;

        if (!isInsideDangerSphere(desired, snapshot, dangerRadiusSq)
                && isValidEtherwarpBlock(level, desired, playerEye, maxRangeSq)) {
            return new SolvedTarget(
                    desired,
                    desired,
                    false,
                    true,
                    0.0,
                    distanceToBlockTop(playerEye, desired)
            );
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
                        candidate.set(desired.getX() + dx, desired.getY() + dy, desired.getZ() + dz);
                        if (isInsideDangerSphere(candidate, snapshot, dangerRadiusSq)) continue;
                        if (!isValidEtherwarpBlock(level, candidate, playerEye, maxRangeSq)) continue;
                        bestDistSq = distSq;
                        bestPos = candidate.immutable();
                    }
                }
            }
        }

        if (bestPos == null) {
            return null;
        }
        return new SolvedTarget(
                bestPos,
                desired,
                true,
                true,
                bestDistSq,
                distanceToBlockTop(playerEye, bestPos)
        );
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
            Vec3 playerEye,
            double maxRangeSq
    ) {
        if (distanceToBlockTopSq(playerEye, floorPos) > maxRangeSq) return false;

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

    private static double distanceToBlockTop(Vec3 eye, BlockPos pos) {
        return Math.sqrt(distanceToBlockTopSq(eye, pos));
    }

    private record PearlProjection(Vec3 landing, boolean fromThrownPearl) {}

    private record DesiredResolution(BlockPos desiredBlock, Vec3 rawTarget) {}

    private record CacheKey(
            BlockPos playerBlock,
            BlockPos desiredTarget,
            long tentacleVersion,
            long safetyMarginBits,
            long maxRangeBits,
            int searchRadius
    ) {}

    public record SolvedTarget(
            BlockPos block,
            BlockPos desiredBlock,
            boolean isFallback,
            boolean safe,
            double distanceToDesiredSq,
            double distanceToPlayer
    ) {}
}
