package com.sudaddons.rend;

import com.sudaddons.config.SudConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.cubemob.MagmaCube;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RendTracker {
    private static final class TrackedBone {
        final int entityId;
        final String owner;
        final long throwTimeMs;
        double closestDistSq = Double.MAX_VALUE;
        long impactTimeMs = -1L;
        boolean matched = false;

        TrackedBone(int entityId, String owner, long throwTimeMs) {
            this.entityId = entityId;
            this.owner = owner;
            this.throwTimeMs = throwTimeMs;
        }
    }

    private static final Pattern DAMAGE_PATTERN =
            Pattern.compile("^[✧★❤⚡]?\\s*([\\d,]+(?:\\.\\d+)?[kKmMbB]?)\\s*[✧★❤⚡]?$");

    private static final long MIN_BONE_FLIGHT_MS = 120L;
    private static final long MAX_BONE_FLIGHT_MS = 1800L;
    private static final long IMPACT_MATCH_WINDOW_MS = 220L;
    private static final long SAME_TICK_AMBIGUITY_MS = 110L;
    private static final long ICE_SPRAY_COOLDOWN_MS = 1500L;
    private static final long RECENT_HELD_WINDOW_MS = 550L;

    private static final double KUUDRA_LAIR_HP_SCALE = 12000.0;

    public static volatile boolean trackingActive = false;
    private static long sessionStartMs = 0L;
    private static long lastIceSprayMs = 0L;
    private static float lastTargetHp = -1f;
    private static int lastTargetId = -1;

    private static final List<TrackedBone> activeBones = new ArrayList<>();
    private static final Set<Integer> seenEntityIds = new HashSet<>();
    private static final Map<String, Long> recentIceSprayHolders = new HashMap<>();
    private static final Map<String, Long> recentPullHolders = new HashMap<>();

    public static final List<String> backboneRows = new ArrayList<>();
    public static final List<String> pullRows = new ArrayList<>();
    public static String iceSprayLine = "Waiting...";
    public static String targetLabel = "None";

    private RendTracker() {}

    public static void startSession(String reason) {
        if (!SudConfig.rendHelperEnabled) return;
        trackingActive = true;
        sessionStartMs = System.currentTimeMillis();
        lastIceSprayMs = 0L;
        lastTargetHp = -1f;
        lastTargetId = -1;
        activeBones.clear();
        seenEntityIds.clear();
        backboneRows.clear();
        pullRows.clear();
        iceSprayLine = "Waiting...";
        targetLabel = SudConfig.devDummyMode ? "Training Dummy" : "Kuudra";
        debug("Started tracking (" + reason + ")");
    }

    public static void stopSession() {
        trackingActive = false;
        activeBones.clear();
        seenEntityIds.clear();
        lastTargetHp = -1f;
        lastTargetId = -1;
        backboneRows.clear();
        pullRows.clear();
        iceSprayLine = "Waiting...";
        targetLabel = "None";
    }

    public static void stopSessionWithSummary() {
        if (trackingActive) {
            printSessionSummary();
        }
        stopSession();
    }

    private static void printSessionSummary() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        mc.player.sendSystemMessage(Component.literal("§6[SudAddons] Rend summary"));
        String iceSpray = iceSprayLine.equals("Waiting...") ? "None" : iceSprayLine;
        mc.player.sendSystemMessage(Component.literal("§bIce Spray: §f" + iceSpray));

        mc.player.sendSystemMessage(Component.literal("§eBackbone:"));
        if (backboneRows.isEmpty()) {
            mc.player.sendSystemMessage(Component.literal("§7  None"));
        } else {
            for (String row : backboneRows) {
                mc.player.sendSystemMessage(Component.literal("§7  - §f" + row));
            }
        }

        mc.player.sendSystemMessage(Component.literal("§cPulls:"));
        if (pullRows.isEmpty()) {
            mc.player.sendSystemMessage(Component.literal("§7  None"));
        } else {
            for (String row : pullRows) {
                mc.player.sendSystemMessage(Component.literal("§7  - §f" + row));
            }
        }
    }

    public static String getElapsedFormatted() {
        if (!trackingActive || sessionStartMs == 0L) return "0.0s";
        double sec = (System.currentTimeMillis() - sessionStartMs) / 1000.0;
        return String.format(Locale.US, "+%.2fs", sec);
    }

    public static void onChatMessage(Component message) {
        if (!SudConfig.rendHelperEnabled) return;
        String plain = stripFormatting(message.getString());
        if (plain.isEmpty()) return;

        if (!SudConfig.devDummyMode) {
            if (plain.contains("POW! SURELY THAT'S IT")
                    || plain.contains("I don't think he has any more in him")
                    || plain.contains("Kuudra has been stunned")) {
                startSession("Chat trigger");
            } else if (plain.contains("KUUDRA DOWN") || plain.contains("DEFEAT")) {
                stopSessionWithSummary();
            }
        }
    }

    public static void onSoundPacket(ClientboundSoundPacket packet) {
        if (!SudConfig.rendHelperEnabled) return;
        if (!trackingActive) return;
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread() || mc.level == null || mc.player == null) return;

        String soundId = packet.getSound().value().location().toString();
        if (!soundId.contains("ender_dragon.growl")) return;

        LivingEntity target = findTarget(mc.level, mc.player);
        if (target == null) return;

        double maxRangeSq = SudConfig.devDummyMode ? 144.0 : 484.0;
        if (target.distanceToSqr(packet.getX(), packet.getY(), packet.getZ()) <= maxRangeSq) {
            recordIceSpray(mc.level, packet.getX(), packet.getY(), packet.getZ(), "sound");
        }
    }

    public static void tick(Minecraft mc) {
        if (!SudConfig.rendHelperEnabled) {
            if (trackingActive) stopSession();
            return;
        }
        if (mc.level == null || mc.player == null) {
            if (trackingActive) stopSession();
            return;
        }
        if (!trackingActive) return;

        long now = System.currentTimeMillis();
        ClientLevel level = mc.level;

        updateHeldItemMemory(level, now);

        LivingEntity target = findTarget(level, mc.player);
        if (target != null) {
            targetLabel = SudConfig.devDummyMode
                    ? "Dummy (" + target.getType().getDescription().getString() + ")"
                    : "Kuudra";
        } else {
            targetLabel = SudConfig.devDummyMode ? "No Dummy Found" : "Searching Kuudra...";
        }

        updateActiveBones(level, target, now);

        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof ArmorStand stand)) continue;
            if (!seenEntityIds.add(stand.getId())) continue;

            if (isBonemerangStand(stand)) {
                Player thrower = findNearestPlayer(level, stand.getX(), stand.getY(), stand.getZ(), 5.5);
                if (thrower != null) {
                    String owner = thrower.getName().getString();
                    activeBones.add(new TrackedBone(stand.getId(), owner, now));
                    debug("Bone thrown by " + owner + " (id=" + stand.getId() + ")");
                }
                continue;
            }

            if (target != null && isIceSprayStand(stand)) {
                double radiusSq = SudConfig.devDummyMode ? 49.0 : 400.0;
                if (stand.distanceToSqr(target) <= radiusSq) {
                    recordIceSpray(level, stand.getX(), stand.getY(), stand.getZ(), "ice-entity");
                }
                continue;
            }

            if (target != null && stand.hasCustomName() && stand.getCustomName() != null) {
                double radiusSq = SudConfig.devDummyMode ? 36.0 : 529.0;
                if (stand.distanceToSqr(target) <= radiusSq) {
                    String raw = stripFormatting(stand.getCustomName().getString()).trim();
                    Matcher m = DAMAGE_PATTERN.matcher(raw);
                    if (m.matches() && containsDigit(raw)) {
                        String dmgText = m.group(1);
                        handleDamageHologram(level, target, dmgText, now);
                    }
                }
            }
        }

        if (target != null) {
            if (target.getId() != lastTargetId) {
                lastTargetId = target.getId();
                lastTargetHp = target.getHealth();
            } else {
                float hp = target.getHealth();
                if (lastTargetHp > 0f && hp < lastTargetHp) {
                    float delta = lastTargetHp - hp;
                    if (!SudConfig.devDummyMode && target instanceof MagmaCube && delta >= 50f) {
                        double scaledDamage = delta * KUUDRA_LAIR_HP_SCALE;
                        recordPull(level, target, formatCompact(scaledDamage), now, "hp-delta");
                    }
                }
                lastTargetHp = hp;
            }
        }

        if (seenEntityIds.size() > 5000) {
            seenEntityIds.clear();
        }
    }

    private static void updateHeldItemMemory(ClientLevel level, long now) {
        for (Player player : level.players()) {
            String name = player.getName().getString();
            ItemStack held = player.getMainHandItem();
            if (held.isEmpty()) continue;

            String itemName = stripFormatting(held.getHoverName().getString()).toLowerCase(Locale.ROOT);
            if (itemName.contains("ice spray")) {
                recentIceSprayHolders.put(name, now);
            }
            if (itemName.contains("terminator")
                    || itemName.contains("bonemerang")
                    || itemName.contains("halberd")
                    || itemName.contains("bow")) {
                recentPullHolders.put(name, now);
            }
        }
    }

    private static void updateActiveBones(ClientLevel level, LivingEntity target, long now) {
        Iterator<TrackedBone> it = activeBones.iterator();
        while (it.hasNext()) {
            TrackedBone bone = it.next();
            if (now - bone.throwTimeMs > MAX_BONE_FLIGHT_MS + 400L) {
                it.remove();
                continue;
            }
            if (target == null) continue;

            Entity ent = level.getEntity(bone.entityId);
            if (ent == null || ent.isRemoved()) {
                if (bone.impactTimeMs < 0L) {
                    bone.impactTimeMs = now;
                }
                continue;
            }

            double distSq = ent.distanceToSqr(target);
            double hitThresholdSq = SudConfig.devDummyMode ? 16.0 : 324.0;
            if (distSq < bone.closestDistSq) {
                bone.closestDistSq = distSq;
                if (distSq <= hitThresholdSq) {
                    bone.impactTimeMs = now;
                }
            } else if (bone.impactTimeMs < 0L && bone.closestDistSq <= hitThresholdSq) {
                bone.impactTimeMs = now;
            }
        }
    }

    private static void handleDamageHologram(ClientLevel level, LivingEntity target, String dmgText, long now) {
        List<TrackedBone> matchedBones = new ArrayList<>();
        for (TrackedBone bone : activeBones) {
            long age = now - bone.throwTimeMs;
            if (age < MIN_BONE_FLIGHT_MS || age > MAX_BONE_FLIGHT_MS) continue;

            if (bone.impactTimeMs > 0L) {
                if (Math.abs(now - bone.impactTimeMs) <= IMPACT_MATCH_WINDOW_MS) {
                    matchedBones.add(bone);
                }
            } else if (age <= 1400L) {
                matchedBones.add(bone);
            }
        }

        if (!matchedBones.isEmpty()) {
            List<String> owners = new ArrayList<>();
            long anchorTime = matchedBones.get(0).impactTimeMs > 0L
                    ? matchedBones.get(0).impactTimeMs
                    : matchedBones.get(0).throwTimeMs;

            for (TrackedBone b : matchedBones) {
                long ref = b.impactTimeMs > 0L ? b.impactTimeMs : b.throwTimeMs;
                if (Math.abs(ref - anchorTime) <= SAME_TICK_AMBIGUITY_MS || matchedBones.size() > 1) {
                    if (!owners.contains(b.owner)) {
                        owners.add(b.owner);
                    }
                }
            }

            String label = String.join(" / ", owners);
            String row = label + ": " + dmgText + " (" + getElapsedFormatted() + ")";
            addBounded(backboneRows, row, 5);
            debug("Backbone -> " + row);

            if (matchedBones.size() == 1) {
                matchedBones.get(0).matched = true;
                activeBones.remove(matchedBones.get(0));
            }
            return;
        }

        if (SudConfig.devDummyMode) {
            recordPull(level, target, dmgText, now, "dummy-holo");
        }
    }

    private static void recordPull(ClientLevel level, LivingEntity target, String dmgText, long now, String source) {
        List<String> pullers = new ArrayList<>();
        double maxDistSq = SudConfig.devDummyMode ? 225.0 : 256.0;

        for (Player player : level.players()) {
            if (player.distanceToSqr(target) > maxDistSq) continue;
            String name = player.getName().getString();
            Long lastHeld = recentPullHolders.get(name);
            if (lastHeld != null && now - lastHeld <= RECENT_HELD_WINDOW_MS) {
                if (!pullers.contains(name)) {
                    pullers.add(name);
                }
            }
        }

        String who = pullers.isEmpty() ? "Unknown" : String.join(" / ", pullers);
        String row = who + ": " + dmgText + " (" + getElapsedFormatted() + ")";
        addBounded(pullRows, row, 5);
        debug("Pull [" + source + "] -> " + row);
    }

    private static void recordIceSpray(ClientLevel level, double x, double y, double z, String source) {
        long now = System.currentTimeMillis();
        if (now - lastIceSprayMs < ICE_SPRAY_COOLDOWN_MS) return;
        lastIceSprayMs = now;

        List<String> sprayers = new ArrayList<>();
        for (Player player : level.players()) {
            if (player.distanceToSqr(x, y, z) > 144.0) continue;
            String name = player.getName().getString();
            Long lastHeld = recentIceSprayHolders.get(name);
            if (lastHeld != null && now - lastHeld <= RECENT_HELD_WINDOW_MS) {
                if (!sprayers.contains(name)) {
                    sprayers.add(name);
                }
            }
        }

        String who = sprayers.isEmpty() ? "Unknown" : String.join(" / ", sprayers);
        iceSprayLine = who + " (" + getElapsedFormatted() + ")";
        debug("Ice Spray [" + source + "] -> " + iceSprayLine);
    }

    private static LivingEntity findTarget(ClientLevel level, Player localPlayer) {
        if (!SudConfig.devDummyMode) {
            for (Entity entity : level.entitiesForRendering()) {
                if (entity instanceof MagmaCube cube && cube.getSize() >= 10) {
                    return cube;
                }
            }
            return null;
        }

        ArmorStand dummyLabel = null;
        double bestLabelDist = 900.0;
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof ArmorStand stand && stand.hasCustomName() && stand.getCustomName() != null) {
                String name = stripFormatting(stand.getCustomName().getString()).toLowerCase(Locale.ROOT);
                if (name.contains("dummy")) {
                    double d = stand.distanceToSqr(localPlayer);
                    if (d < bestLabelDist) {
                        bestLabelDist = d;
                        dummyLabel = stand;
                    }
                }
            }
        }

        LivingEntity bestMob = null;
        double bestMobDist = dummyLabel != null ? 16.0 : 625.0;
        Entity anchor = dummyLabel != null ? dummyLabel : localPlayer;

        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living)) continue;
            if (living instanceof ArmorStand || living instanceof Player) continue;
            double d = living.distanceToSqr(anchor);
            if (d < bestMobDist) {
                bestMobDist = d;
                bestMob = living;
            }
        }
        return bestMob;
    }

    private static boolean isBonemerangStand(ArmorStand stand) {
        ItemStack head = stand.getItemBySlot(EquipmentSlot.HEAD);
        ItemStack hand = stand.getItemBySlot(EquipmentSlot.MAINHAND);
        return (!head.isEmpty() && head.getItem() == Items.BONE)
                || (!hand.isEmpty() && hand.getItem() == Items.BONE);
    }

    private static boolean isIceSprayStand(ArmorStand stand) {
        ItemStack head = stand.getItemBySlot(EquipmentSlot.HEAD);
        if (head.isEmpty()) return false;
        return head.getItem() == Items.ICE || head.getItem() == Items.PACKED_ICE;
    }

    private static Player findNearestPlayer(ClientLevel level, double x, double y, double z, double maxDist) {
        Player closest = null;
        double bestSq = maxDist * maxDist;
        for (Player p : level.players()) {
            double dSq = p.distanceToSqr(x, y, z);
            if (dSq < bestSq) {
                bestSq = dSq;
                closest = p;
            }
        }
        return closest;
    }

    private static void addBounded(List<String> list, String value, int maxSize) {
        list.add(value);
        while (list.size() > maxSize) {
            list.remove(0);
        }
    }

    private static String stripFormatting(String input) {
        return input == null ? "" : input.replaceAll("§.", "");
    }

    private static boolean containsDigit(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isDigit(s.charAt(i))) return true;
        }
        return false;
    }

    private static String formatCompact(double value) {
        if (value >= 1_000_000_000.0) return String.format(Locale.US, "%.2fB", value / 1_000_000_000.0);
        if (value >= 1_000_000.0) return String.format(Locale.US, "%.2fM", value / 1_000_000.0);
        if (value >= 1_000.0) return String.format(Locale.US, "%.1fK", value / 1_000.0);
        return String.format(Locale.US, "%.0f", value);
    }

    private static void debug(String msg) {
        if (!SudConfig.debugChat) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.sendSystemMessage(Component.literal("§8[§6SudAddons§8] §7" + msg));
        }
    }
}
