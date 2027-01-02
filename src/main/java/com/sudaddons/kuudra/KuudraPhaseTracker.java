package com.sudaddons.kuudra;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;

import java.lang.ref.WeakReference;
import java.util.Locale;

/**
 * Kuudra encounter phase detector used to gate tentacle tracking,
 * the etherwarp solver, the Rend/Ice Spray tracker, and the Last Breath tracker.
 *
 * <p>Boss lair / Rend tracking activates once the player teleports down below
 * {@link #BOSS_AREA_PLAYER_Y_MAX} (the T5 boss area sits around {@code y = 6}),
 * and stays active until run end ({@code KUUDRA DOWN!} / {@code DEFEAT}),
 * sustained exit above {@link #BOSS_AREA_EXIT_Y}, world change, or disconnect.
 */
public final class KuudraPhaseTracker {
    public enum Phase {
        IDLE,
        SUPPLIES,
        BUILD,
        EATEN,
        STUN,
        KILL,
        END
    }

    public enum TrackerState {
        IDLE,
        ARMED_WAIT_TP,
        ACTIVE
    }

    private static final double BOSS_AREA_PLAYER_Y_MAX = 30.0;
    private static final double BOSS_AREA_EXIT_Y = 65.0;
    private static final double BOSS_AREA_XZ_RANGE = 100.0;
    private static final double KUUDRA_DROP_Y_THRESHOLD = 60.0;
    private static final int ARRIVAL_DEBOUNCE_TICKS = 3;
    private static final int EXIT_DEBOUNCE_TICKS = 20;

    private static Phase phase = Phase.IDLE;
    private static TrackerState trackerState = TrackerState.IDLE;
    private static int arrivalDebounceTicks = 0;
    private static int exitDebounceTicks = 0;
    private static boolean manualOverride = false;
    private static WeakReference<ClientLevel> lastLevel = new WeakReference<>(null);

    private KuudraPhaseTracker() {}

    public static Phase phase() {
        return phase;
    }

    public static TrackerState trackerState() {
        return trackerState;
    }

    public static boolean isRendTrackingActive() {
        return trackerState == TrackerState.ACTIVE;
    }

    public static boolean isTentaclePhaseActive() {
        return phase == Phase.SUPPLIES || phase == Phase.KILL;
    }

    public static void setManualPhase(Phase next) {
        phase = next == null ? Phase.IDLE : next;
        manualOverride = phase != Phase.IDLE;
        arrivalDebounceTicks = 0;
        exitDebounceTicks = 0;
        trackerState = phase == Phase.KILL ? TrackerState.ACTIVE : TrackerState.IDLE;
        if (!isTentaclePhaseActive()) {
            KuudraTentacleTracker.reset();
            KuudraEtherwarpSolver.reset();
        }
    }

    public static void clearManualOverride() {
        manualOverride = false;
        reset();
    }

    public static void reset() {
        phase = Phase.IDLE;
        trackerState = TrackerState.IDLE;
        arrivalDebounceTicks = 0;
        exitDebounceTicks = 0;
        manualOverride = false;
        KuudraTentacleTracker.reset();
        KuudraEtherwarpSolver.reset();
    }

    public static void tick(Minecraft client) {
        if (client == null || client.level == null) {
            if (lastLevel.get() != null || phase != Phase.IDLE || trackerState != TrackerState.IDLE) {
                lastLevel = new WeakReference<>(null);
                reset();
            }
            return;
        }
        if (client.level != lastLevel.get()) {
            lastLevel = new WeakReference<>(client.level);
            if (!manualOverride) {
                phase = Phase.IDLE;
                trackerState = TrackerState.IDLE;
                arrivalDebounceTicks = 0;
                exitDebounceTicks = 0;
            }
            KuudraTentacleTracker.reset();
            KuudraEtherwarpSolver.reset();
        }
        if (manualOverride || phase == Phase.END) {
            return;
        }

        // Primary boss lair detection: player Y drops below y=30 (boss area is around y=6).
        if (client.player != null) {
            double playerX = client.player.getX();
            double playerY = client.player.getY();
            double playerZ = client.player.getZ();
            boolean inBossXZ = phase != Phase.IDLE
                    || (Math.abs(playerX - KuudraConstants.ARENA_CENTER_X) <= BOSS_AREA_XZ_RANGE
                    && Math.abs(playerZ - KuudraConstants.ARENA_CENTER_Z) <= BOSS_AREA_XZ_RANGE);

            if (inBossXZ && playerY < BOSS_AREA_PLAYER_Y_MAX) {
                exitDebounceTicks = 0;
                if (phase != Phase.KILL) {
                    phase = Phase.KILL;
                }
                if (trackerState != TrackerState.ACTIVE) {
                    trackerState = TrackerState.ARMED_WAIT_TP;
                    arrivalDebounceTicks++;
                    if (arrivalDebounceTicks >= ARRIVAL_DEBOUNCE_TICKS) {
                        trackerState = TrackerState.ACTIVE;
                        arrivalDebounceTicks = 0;
                    }
                }
                return;
            }

            if (trackerState == TrackerState.ACTIVE) {
                if (playerY >= BOSS_AREA_EXIT_Y) {
                    exitDebounceTicks++;
                    if (exitDebounceTicks >= EXIT_DEBOUNCE_TICKS) {
                        trackerState = TrackerState.IDLE;
                        exitDebounceTicks = 0;
                        arrivalDebounceTicks = 0;
                    }
                } else {
                    exitDebounceTicks = 0;
                }
                return;
            }

            if (trackerState == TrackerState.ARMED_WAIT_TP && playerY >= BOSS_AREA_PLAYER_Y_MAX) {
                arrivalDebounceTicks = 0;
            }
        }

        if (phase == Phase.IDLE) {
            return;
        }

        // Also arm ARMED_WAIT_TP early when Kuudra drops below y=60 after stun.
        if ((phase == Phase.STUN || phase == Phase.EATEN) && trackerState == TrackerState.IDLE) {
            for (Entity entity : client.level.entitiesForRendering()) {
                if (entity instanceof AbstractCubeMob cube
                        && cube.getSize() == KuudraConstants.KUUDRA_BOSS_CUBE_SIZE
                        && cube.getY() < KUUDRA_DROP_Y_THRESHOLD) {
                    enterKillPhaseArmWaitTp();
                    break;
                }
            }
        }
    }

    public static void onChatMessage(Component message) {
        if (message == null || manualOverride) return;
        String plain = stripFormatting(message.getString()).trim().toLowerCase(Locale.ROOT);
        if (plain.isEmpty()) return;

        if (plain.contains("okay adventurers, i will go and fish up kuudra")
                || plain.contains("i will go and fish up kuudra")) {
            setPhase(Phase.SUPPLIES);
            LastBreathTracker.reset();
        } else if (plain.contains("omg! great work collecting my supplies")
                || plain.contains("great work collecting my supplies")) {
            setPhase(Phase.BUILD);
        } else if (plain.contains("phew! the ballista is finally ready")
                || plain.contains("the ballista is finally ready")) {
            setPhase(Phase.EATEN);
        } else if (plain.contains("has been stunned")
                || plain.contains("is stunned")) {
            setPhase(Phase.STUN);
        } else if (plain.contains("i've never seen kuudra like this")
                || plain.contains("finish him")
                || plain.contains("whoa! you're doing great! keep it up")) {
            enterKillPhaseArmWaitTp();
        } else if (plain.contains("kuudra down!")
                || plain.contains("defeat!")
                || plain.equals("defeat")) {
            setPhase(Phase.END);
        }
    }

    private static void enterKillPhaseArmWaitTp() {
        if (phase == Phase.KILL) return;
        phase = Phase.KILL;
        trackerState = TrackerState.ARMED_WAIT_TP;
        arrivalDebounceTicks = 0;
        exitDebounceTicks = 0;
    }

    private static void setPhase(Phase next) {
        if (phase == next) return;
        boolean wasActive = isTentaclePhaseActive();
        phase = next;
        trackerState = TrackerState.IDLE;
        arrivalDebounceTicks = 0;
        exitDebounceTicks = 0;
        boolean nowActive = isTentaclePhaseActive();
        if ((!nowActive && wasActive) || next == Phase.SUPPLIES || next == Phase.END) {
            KuudraTentacleTracker.reset();
            KuudraEtherwarpSolver.reset();
        }
    }

    static String stripFormatting(String text) {
        return text.replaceAll("(?i)§[0-9A-FK-ORX]", "");
    }
}
