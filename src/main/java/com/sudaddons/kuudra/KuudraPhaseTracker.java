package com.sudaddons.kuudra;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;

import java.util.Locale;

/**
 * Lightweight Kuudra encounter phase detector used to gate tentacle tracking
 * and the single-target etherwarp pre-look solver.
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

    private static Phase phase = Phase.IDLE;
    private static boolean manualOverride = false;
    private static ClientLevel lastLevel = null;

    private KuudraPhaseTracker() {}

    public static Phase phase() {
        return phase;
    }

    public static boolean isTentaclePhaseActive() {
        return phase == Phase.SUPPLIES || phase == Phase.KILL;
    }

    public static void setManualPhase(Phase next) {
        phase = next == null ? Phase.IDLE : next;
        manualOverride = phase != Phase.IDLE;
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
        manualOverride = false;
        KuudraTentacleTracker.reset();
        KuudraEtherwarpSolver.reset();
    }

    public static void tick(Minecraft client) {
        if (client == null || client.level == null) {
            if (lastLevel != null || phase != Phase.IDLE) {
                lastLevel = null;
                reset();
            }
            return;
        }
        if (client.level != lastLevel) {
            lastLevel = client.level;
            if (!manualOverride) {
                phase = Phase.IDLE;
            }
            KuudraTentacleTracker.reset();
            KuudraEtherwarpSolver.reset();
        }
        if (manualOverride || phase == Phase.IDLE || phase == Phase.END) {
            return;
        }
        // Detect transition into the final lair/KILL phase when Kuudra drops below y=60.
        if (phase == Phase.STUN || phase == Phase.EATEN) {
            for (Entity entity : client.level.entitiesForRendering()) {
                if (entity instanceof AbstractCubeMob cube
                        && cube.getSize() == KuudraConstants.KUUDRA_BOSS_CUBE_SIZE
                        && cube.getY() < 60.0) {
                    setPhase(Phase.KILL);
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
            setPhase(Phase.KILL);
        } else if (plain.contains("kuudra down!")
                || plain.contains("defeat")
                || plain.contains("you have been teleported")) {
            setPhase(Phase.END);
        }
    }

    private static void setPhase(Phase next) {
        if (phase == next) return;
        boolean wasActive = isTentaclePhaseActive();
        phase = next;
        boolean nowActive = isTentaclePhaseActive();
        if (!nowActive && wasActive) {
            KuudraTentacleTracker.reset();
            KuudraEtherwarpSolver.reset();
        } else if (next == Phase.SUPPLIES) {
            KuudraTentacleTracker.reset();
            KuudraEtherwarpSolver.reset();
        }
    }

    static String stripFormatting(String text) {
        return text.replaceAll("(?i)§[0-9A-FK-ORX]", "");
    }
}
