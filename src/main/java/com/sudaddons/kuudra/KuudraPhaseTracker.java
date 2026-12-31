package com.sudaddons.kuudra;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;

import java.util.Locale;

/**
 * Lightweight Kuudra encounter phase detector used to gate tentacle tracking,
 * the etherwarp solver, and post-stun teleport-down arrival state.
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

    private static final double LAIR_FLOOR_Y_THRESHOLD = 60.0;
    private static final double MIN_TP_DROP_BLOCKS = 12.0;
    private static final int ARRIVAL_DEBOUNCE_TICKS = 4;

    private static Phase phase = Phase.IDLE;
    private static TrackerState trackerState = TrackerState.IDLE;
    private static double armedAtPlayerY = Double.NaN;
    private static int arrivalDebounceTicks = 0;
    private static boolean manualOverride = false;
    private static ClientLevel lastLevel = null;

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
        armedAtPlayerY = Double.NaN;
        if (phase == Phase.KILL) {
            trackerState = TrackerState.ACTIVE;
        } else {
            trackerState = TrackerState.IDLE;
        }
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
        armedAtPlayerY = Double.NaN;
        arrivalDebounceTicks = 0;
        manualOverride = false;
        KuudraTentacleTracker.reset();
        KuudraEtherwarpSolver.reset();
    }

    public static void tick(Minecraft client) {
        if (client == null || client.level == null) {
            if (lastLevel != null || phase != Phase.IDLE || trackerState != TrackerState.IDLE) {
                lastLevel = null;
                reset();
            }
            return;
        }
        if (client.level != lastLevel) {
            lastLevel = client.level;
            if (!manualOverride) {
                phase = Phase.IDLE;
                trackerState = TrackerState.IDLE;
                armedAtPlayerY = Double.NaN;
                arrivalDebounceTicks = 0;
            }
            KuudraTentacleTracker.reset();
            KuudraEtherwarpSolver.reset();
        }
        if (manualOverride || phase == Phase.IDLE || phase == Phase.END) {
            return;
        }

        double playerY = client.player == null ? Double.NaN : client.player.getY();

        // Detect transition from STUN/EATEN into KILL, arming the post-stun teleport-down gate.
        if (phase == Phase.STUN || phase == Phase.EATEN) {
            for (Entity entity : client.level.entitiesForRendering()) {
                if (entity instanceof AbstractCubeMob cube
                        && cube.getSize() == KuudraConstants.KUUDRA_BOSS_CUBE_SIZE
                        && cube.getY() < LAIR_FLOOR_Y_THRESHOLD) {
                    enterKillPhaseArmWaitTp(playerY);
                    break;
                }
            }
        }

        // Wait for confirmed downward teleport-down arrival before activating tracking.
        if (trackerState == TrackerState.ARMED_WAIT_TP) {
            if (client.player == null) {
                arrivalDebounceTicks = 0;
                return;
            }
            if (!Double.isFinite(armedAtPlayerY)) {
                armedAtPlayerY = playerY;
            }
            boolean droppedDown = playerY < LAIR_FLOOR_Y_THRESHOLD
                    && (armedAtPlayerY - playerY >= MIN_TP_DROP_BLOCKS || playerY < 50.0);
            if (droppedDown) {
                arrivalDebounceTicks++;
                if (arrivalDebounceTicks >= ARRIVAL_DEBOUNCE_TICKS) {
                    trackerState = TrackerState.ACTIVE;
                    arrivalDebounceTicks = 0;
                }
            } else {
                arrivalDebounceTicks = 0;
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
            Minecraft mc = Minecraft.getInstance();
            double playerY = (mc != null && mc.player != null) ? mc.player.getY() : Double.NaN;
            enterKillPhaseArmWaitTp(playerY);
        } else if (plain.contains("kuudra down!")
                || plain.contains("defeat")
                || plain.contains("you have been teleported")) {
            setPhase(Phase.END);
        }
    }

    private static void enterKillPhaseArmWaitTp(double playerY) {
        if (phase == Phase.KILL) return;
        phase = Phase.KILL;
        trackerState = TrackerState.ARMED_WAIT_TP;
        armedAtPlayerY = playerY;
        arrivalDebounceTicks = 0;
    }

    private static void setPhase(Phase next) {
        if (phase == next) return;
        boolean wasActive = isTentaclePhaseActive();
        phase = next;
        trackerState = TrackerState.IDLE;
        armedAtPlayerY = Double.NaN;
        arrivalDebounceTicks = 0;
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
