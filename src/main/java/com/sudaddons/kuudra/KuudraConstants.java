package com.sudaddons.kuudra;

import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Single source of truth for Kuudra tentacle, bridge, pre-spot, supply-group,
 * and pearl-simulation constants from the PhantomAddons brief.
 */
public final class KuudraConstants {
    // TentacleReach constants
    public static final double ARENA_CENTER_X = -102.0;
    public static final double ARENA_CENTER_Z = -106.0;
    public static final double TENTACLE_DANGER_Y = 67.0;
    public static final double TENTACLE_DANGER_RADIUS = 20.0;
    public static final double TENTACLE_MATCH_TOLERANCE = 1.0;
    public static final double TENTACLE_MATCH_TOLERANCE_SQ =
            TENTACLE_MATCH_TOLERANCE * TENTACLE_MATCH_TOLERANCE;
    public static final double TENTACLE_MAX_XZ_DISTANCE = 60.0;
    public static final int TENTACLE_FALLING_HIDE_TICKS = 5;
    public static final int TENTACLE_STALE_EXPIRE_TICKS = 40;
    public static final int KUUDRA_BOSS_CUBE_SIZE = 30;

    // Exact bridge animation bounds: x in [-93.0, -83.0], z in [-143.0, -140.0] or [-160.0, -157.0]
    public static final double BRIDGE_MIN_X = -93.0;
    public static final double BRIDGE_MAX_X = -83.0;
    public static final BoundsXZ BRIDGE_BOUNDS_NEAR = new BoundsXZ(BRIDGE_MIN_X, BRIDGE_MAX_X, -143.0, -140.0);
    public static final BoundsXZ BRIDGE_BOUNDS_FAR = new BoundsXZ(BRIDGE_MIN_X, BRIDGE_MAX_X, -160.0, -157.0);

    // Populated with exact KnownTentacleSpots when provided; when empty, other TentacleReach filters still apply.
    public static final List<SpotXZ> KNOWN_TENTACLE_SPOTS = List.of();

    // EtherwarpWaypointManager constants
    public static final double PRE_RANGE = 20.0;
    public static final double PRE_RANGE_SQ = PRE_RANGE * PRE_RANGE;
    public static final double SUPPLY_MATCH_RANGE = 15.0;
    public static final double SUPPLY_MATCH_RANGE_SQ = SUPPLY_MATCH_RANGE * SUPPLY_MATCH_RANGE;

    // Pearl simulation constants
    public static final double PEARL_SIM_SPEED = 1.5;
    public static final double PEARL_SIM_DRAG = 0.99;
    public static final double PEARL_SIM_GRAVITY = 0.03;
    public static final int PEARL_SIM_MAX_TICKS = 120;

    // Exact PRE_SPOTS and default etherwarp targets from EtherwarpWaypointManager
    public static final List<PreSpotDef> PRE_SPOTS = List.of(
            new PreSpotDef(
                    SupplySpot.SHOP,
                    new Vec3(-81.0, 76.0, -143.0),
                    List.of(
                            new BlockPos(-98, 79, -113),
                            new BlockPos(-106, 79, -113),
                            new BlockPos(-98, 79, -99)
                    )
            ),
            new PreSpotDef(
                    SupplySpot.TRIANGLE,
                    new Vec3(-67.5, 77.0, -122.5),
                    List.of(
                            new BlockPos(-94, 79, -106),
                            new BlockPos(-110, 79, -106),
                            new BlockPos(-106, 79, -99)
                    )
            ),
            new PreSpotDef(
                    SupplySpot.SLASH,
                    new Vec3(-113.5, 77.0, -68.5),
                    List.of(
                            new BlockPos(-98, 79, -113),
                            new BlockPos(-110, 79, -106),
                            new BlockPos(-98, 79, -99)
                    )
            ),
            new PreSpotDef(
                    SupplySpot.EQUALS,
                    new Vec3(-65.5, 76.0, -87.5),
                    List.of(
                            new BlockPos(-98, 79, -113),
                            new BlockPos(-106, 79, -113),
                            new BlockPos(-106, 79, -99)
                    )
            )
    );

    // Exact GROUPS from EtherwarpWaypointManager
    public static final SupplyGroup GROUP_SHOP = new SupplyGroup(
            SupplySpot.SHOP,
            List.of(
                    new Vec3(-72.5, 79.0, -135.5),
                    new Vec3(-87.5, 79.0, -127.5)
            ),
            SplitAxis.X,
            -80.0
    );
    public static final SupplyGroup GROUP_X_CANNON = new SupplyGroup(
            SupplySpot.X_CANNON,
            List.of(
                    new Vec3(-135.5, 79.0, -126.5),
                    new Vec3(-129.5, 79.0, -114.5)
            ),
            SplitAxis.Z,
            -120.5
    );
    public static final SupplyGroup GROUP_SQUARE = new SupplyGroup(
            SupplySpot.SQUARE,
            List.of(new Vec3(-139.5, 79.0, -89.5)),
            SplitAxis.NONE,
            0.0
    );
    public static final List<SupplyGroup> SUPPLY_GROUPS = List.of(
            GROUP_SHOP,
            GROUP_X_CANNON,
            GROUP_SQUARE
    );

    private KuudraConstants() {}

    public static boolean isWithinArenaXZ(double x, double z) {
        return Math.abs(x - ARENA_CENTER_X) <= TENTACLE_MAX_XZ_DISTANCE
                && Math.abs(z - ARENA_CENTER_Z) <= TENTACLE_MAX_XZ_DISTANCE;
    }

    public static boolean isInsideBridgeAnimationBounds(double x, double z) {
        return BRIDGE_BOUNDS_NEAR.contains(x, z) || BRIDGE_BOUNDS_FAR.contains(x, z);
    }

    public static boolean matchesKnownTentacleSpot(double x, double z) {
        if (KNOWN_TENTACLE_SPOTS.isEmpty()) {
            return true;
        }
        for (SpotXZ spot : KNOWN_TENTACLE_SPOTS) {
            double dx = x - spot.x();
            double dz = z - spot.z();
            if (dx * dx + dz * dz <= TENTACLE_MATCH_TOLERANCE_SQ) {
                return true;
            }
        }
        return false;
    }

    public static PreSpotDef findPreSpot(SupplySpot spot) {
        if (spot == null) return null;
        for (PreSpotDef def : PRE_SPOTS) {
            if (def.spot() == spot) return def;
        }
        return null;
    }

    /**
     * Standard Kuudra second-crate role priority for a player's assigned pre-spot given the
     * {@code missingSpots} reported via {@code No <pre>} party callouts.
     *
     * <p>Centralized here so role assignments can be adjusted in one place:
     * <ul>
     *   <li>{@code TRIANGLE} -> {@code SHOP}</li>
     *   <li>{@code SLASH} -> {@code SQUARE}</li>
     *   <li>{@code X} -> {@code X_CANNON}</li>
     *   <li>{@code SHOP} -> {@code SHOP}</li>
     *   <li>{@code EQUALS} -> covers whichever pre did not spawn ({@code TRIANGLE -> SHOP},
     *       {@code SLASH -> SQUARE}, {@code X -> X_CANNON}), otherwise defaults to
     *       {@code [SHOP, X_CANNON, SQUARE]}</li>
     * </ul>
     */
    public static List<SupplySpot> resolveSecondCratePriorities(
            SupplySpot assignedPre,
            Set<SupplySpot> missingSpots
    ) {
        if (assignedPre == null) {
            return List.of();
        }
        Set<SupplySpot> missing = missingSpots == null ? Set.of() : missingSpots;
        return switch (assignedPre) {
            case TRIANGLE -> List.of(SupplySpot.SHOP);
            case SLASH -> List.of(SupplySpot.SQUARE);
            case X, X_CANNON -> List.of(SupplySpot.X_CANNON);
            case SHOP -> List.of(SupplySpot.SHOP);
            case SQUARE -> List.of(SupplySpot.SQUARE);
            case EQUALS -> {
                if (missing.contains(SupplySpot.TRIANGLE)) {
                    yield List.of(SupplySpot.SHOP, SupplySpot.X_CANNON, SupplySpot.SQUARE);
                }
                if (missing.contains(SupplySpot.SLASH)) {
                    yield List.of(SupplySpot.SQUARE, SupplySpot.SHOP, SupplySpot.X_CANNON);
                }
                if (missing.contains(SupplySpot.X)) {
                    yield List.of(SupplySpot.X_CANNON, SupplySpot.SHOP, SupplySpot.SQUARE);
                }
                yield List.of(SupplySpot.SHOP, SupplySpot.X_CANNON, SupplySpot.SQUARE);
            }
        };
    }

    public static Vec3 resolveGroupTarget(SupplyGroup group, Vec3 reference) {
        if (group == null || group.positions().isEmpty()) return null;
        if (group.positions().size() == 1 || group.splitAxis() == SplitAxis.NONE) {
            return group.positions().getFirst();
        }
        boolean selectSecond = switch (group.splitAxis()) {
            case X -> reference.x < group.splitThreshold();
            case Z -> reference.z < group.splitThreshold();
            case NONE -> false;
        };
        return group.positions().get(selectSecond ? 1 : 0);
    }

    public record SpotXZ(double x, double z) {}

    public record BoundsXZ(double minX, double maxX, double minZ, double maxZ) {
        public boolean contains(double x, double z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    public record PreSpotDef(SupplySpot spot, Vec3 pos, List<BlockPos> defaults) {}

    public enum SplitAxis {
        NONE,
        X,
        Z
    }

    public record SupplyGroup(
            SupplySpot spot,
            List<Vec3> positions,
            SplitAxis splitAxis,
            double splitThreshold
    ) {}

    public enum SupplySpot {
        SHOP("Shop"),
        TRIANGLE("Triangle"),
        SLASH("Slash"),
        EQUALS("Equals"),
        X("X"),
        X_CANNON("X Cannon"),
        SQUARE("Square");

        private final String displayName;

        SupplySpot(String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }

        public static SupplySpot parse(String raw) {
            if (raw == null || raw.isBlank()) return null;
            String normalized = raw.trim().toUpperCase(Locale.ROOT)
                    .replace("-", "_")
                    .replace(" ", "_");
            return switch (normalized) {
                case "SHOP" -> SHOP;
                case "TRI", "TRIANGLE" -> TRIANGLE;
                case "/", "SLASH" -> SLASH;
                case "=", "EQ", "EQUALS" -> EQUALS;
                case "X" -> X;
                case "XCANNON", "X_CANNON", "CANNON" -> X_CANNON;
                case "SQ", "SQUARE" -> SQUARE;
                default -> null;
            };
        }
    }
}
