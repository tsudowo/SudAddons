package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Post-pearl etherwarp destination solver for Kuudra.
 *
 * <p>Resolves the anchored etherwarp destination block directly from the active spot/override
 * (defaulting {@code EQUALS -> SQUARE} when no override is set), checks 3D tentacle sphere
 * danger ({@code radius = 20.0 + safetyMargin} around {@code y = 67.0}) and etherwarp legality,
 * and falls back to the closest safe, legal block via outward ring search when blocked.
 */
public final class KuudraEtherwarpSolver {
    private static final int VERTICAL_SEARCH_RADIUS = 4;
    private static final Pattern NO_PRE_PATTERN = Pattern.compile(
            "\\bno\\s+(triangle|tri|equals|eq|=|slash|/|x\\s*cannon|xcannon|cannon|x|shop|square|sq)\\b",
            Pattern.CASE_INSENSITIVE
    );

    private static final Set<KuudraConstants.SupplySpot> MISSING_SPOTS =
            EnumSet.noneOf(KuudraConstants.SupplySpot.class);
    private static CacheKey lastCacheKey = null;
    private static volatile SolvedTarget currentTarget = null;
    private static volatile StatusSnapshot statusSnapshot =
            new StatusSnapshot(null, null, null, false);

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
        currentTarget = null;
        statusSnapshot = new StatusSnapshot(null, null, null, false);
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
            currentTarget = null;
            statusSnapshot = new StatusSnapshot(null, null, null, false);
            return;
        }

        ClientLevel level = client.level;
        LocalPlayer player = client.player;
        DestinationResolution resolution = resolveDestination(player.position());
        if (resolution == null) {
            lastCacheKey = null;
            currentTarget = null;
            statusSnapshot = new StatusSnapshot(null, null, null, false);
            return;
        }

        BlockPos destinationBlock = resolution.destinationBlock();
        KuudraTentacleTracker.TentacleSnapshot snapshot = KuudraTentacleTracker.snapshot();
        BlockPos playerBlock = player.blockPosition();
        double safetyMargin = Math.max(0.0, SudConfig.etherwarpSafetyMargin);
        double maxRange = Math.max(1.0, SudConfig.etherwarpMaxRange);
        int searchRadius = Math.max(1, Math.min(32, SudConfig.etherwarpSearchRadius));

        CacheKey key = new CacheKey(
                playerBlock,
                destinationBlock,
                snapshot.version(),
                Double.doubleToLongBits(safetyMargin),
                Double.doubleToLongBits(maxRange),
                searchRadius
        );
        if (!key.equals(lastCacheKey)) {
            SolvedTarget solved = solveSafeBlock(
                    level,
                    player.getEyePosition(),
                    destinationBlock,
                    snapshot,
                    safetyMargin,
                    maxRange,
                    searchRadius
            );
            lastCacheKey = key;
            currentTarget = solved;
        }

        SolvedTarget active = currentTarget;
        statusSnapshot = new StatusSnapshot(
                resolution.spot(),
                destinationBlock,
                active == null ? null : active.block(),
                active != null && active.isFallback()
        );
    }

    /**
     * Resolves the anchored destination block from the configured spot override or the nearest
     * active pre-spot, defaulting {@code EQUALS -> SQUARE} when no override is configured.
     */
    private static DestinationResolution resolveDestination(Vec3 playerPos) {
        String configured = SudConfig.kuudraPreSpot == null
                ? "AUTO"
                : SudConfig.kuudraPreSpot.trim().toUpperCase(Locale.ROOT);
        boolean hasOverride = !"AUTO".equals(configured);

        KuudraConstants.SupplySpot spot = null;
        if (hasOverride) {
            KuudraConstants.SupplySpot parsed = KuudraConstants.SupplySpot.parse(configured);
            if (parsed != null && !MISSING_SPOTS.contains(parsed)) {
                spot = parsed;
            }
        }

        if (spot == null) {
            KuudraConstants.PreSpotDef nearest = findNearestPreSpotInRange(playerPos);
            if (nearest != null) {
                spot = nearest.spot();
            } else {
                spot = KuudraConstants.SupplySpot.EQUALS;
            }
        }

        // Default EQUALS -> SQUARE when offline / no explicit override is set.
        if (!hasOverride && spot == KuudraConstants.SupplySpot.EQUALS) {
            spot = KuudraConstants.SupplySpot.SQUARE;
        }

        BlockPos destinationBlock = destinationBlockForSpot(spot, playerPos);
        if (destinationBlock == null) {
            return null;
        }
        return new DestinationResolution(spot, destinationBlock);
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

    private static SolvedTarget solveSafeBlock(
            ClientLevel level,
            Vec3 playerEye,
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
                && isValidEtherwarpBlock(level, destination, playerEye, maxRangeSq)) {
            return new SolvedTarget(
                    destination,
                    destination,
                    false,
                    true,
                    0.0,
                    distanceToBlockTop(playerEye, destination)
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
                        candidate.set(destination.getX() + dx, destination.getY() + dy, destination.getZ() + dz);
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
                destination,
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

    private record DestinationResolution(KuudraConstants.SupplySpot spot, BlockPos destinationBlock) {}

    private record CacheKey(
            BlockPos playerBlock,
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
            boolean fallbackUsed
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
