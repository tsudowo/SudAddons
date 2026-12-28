package com.sudaddons.rend;

import com.sudaddons.config.SudConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.cubemob.MagmaCube;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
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

    private static final Pattern DAMAGE_PATTERN = Pattern.compile(
            "^\\s*[✧✦★☆✪✯✵✷❤⚡\\s]*([0-9][0-9,]*(?:\\.[0-9]+)?\\s*[kKmMbB]?)"
                    + "\\s*[✧✦★☆✪✯✵✷❤⚡\\s]*$"
    );

    private static final long MIN_BONE_FLIGHT_MS = 120L;
    private static final long MAX_BONE_FLIGHT_MS = 1800L;
    private static final long IMPACT_MATCH_WINDOW_MS = 220L;
    private static final long SAME_TICK_AMBIGUITY_MS = 110L;
    private static final long ICE_SPRAY_COOLDOWN_MS = 1500L;
    private static final long ICE_SPRAY_CONFIRM_WINDOW_MS = 1300L;
    private static final double ICE_SPRAY_PARTICLE_HITBOX_MARGIN = 3.0;
    private static final double ICE_SPRAY_VISUAL_ABOVE_TARGET_MAX = 3.0;
    private static final long REND_PULL_CUE_WINDOW_MS = 900L;
    private static final long BACKBONE_PULL_EXCLUSION_MS = 1000L;
    private static final long RECENT_HELD_WINDOW_MS = 550L;
    private static final int MAX_PENDING_ICE_SPRAYS = 8;

    private static final double KUUDRA_LAIR_HP_SCALE = 12000.0;

    public static volatile boolean trackingActive = false;
    private static long sessionStartMs = 0L;
    private static long lastIceSprayMs = 0L;
    private static float lastTargetHp = -1f;
    private static int lastTargetId = -1;
    private static int lastTargetArrowCount = -1;
    private static long lastRendCueMs = 0L;
    private static int lastRendCueTargetId = -1;
    private static long lastBackboneDamageMs = 0L;

    private static final List<TrackedBone> activeBones = new ArrayList<>();
    private static final Set<Integer> seenEntityIds = new HashSet<>();
    private static final Set<Integer> seenBoneEntityIds = new HashSet<>();
    private static final Set<Integer> debuggedCandidateIds = new HashSet<>();
    private static final Map<String, Long> recentIceSprayHolders = new HashMap<>();
    private static final Map<String, Long> recentPullHolders = new HashMap<>();
    private static final List<IceSprayCandidate> pendingIceSprays = new ArrayList<>();

    public static final List<String> backboneRows = new ArrayList<>();
    public static final List<String> pullRows = new ArrayList<>();
    public static String iceSprayLine = "Waiting...";
    public static String targetLabel = "None";
    private static PendingPull pendingPull;

    private record IceSprayStatus(int frozenTicks, boolean freezing, boolean fullyFrozen, int slownessTicks) {
        static IceSprayStatus capture(LivingEntity target) {
            MobEffectInstance slowness = target.getEffect(MobEffects.SLOWNESS);
            return new IceSprayStatus(
                    target.getTicksFrozen(),
                    target.isFreezing(),
                    target.isFullyFrozen(),
                    slowness == null ? -1 : slowness.getDuration()
            );
        }
    }

    private static final class IceSprayCandidate {
        private final long timeMs;
        private final int targetId;
        private final double soundX;
        private final double soundY;
        private final double soundZ;
        private final float initialHealth;
        private final IceSprayStatus initialStatus;
        private String lastNearMiss;

        IceSprayCandidate(
                long timeMs,
                int targetId,
                double soundX,
                double soundY,
                double soundZ,
                float initialHealth,
                IceSprayStatus initialStatus
        ) {
            this.timeMs = timeMs;
            this.targetId = targetId;
            this.soundX = soundX;
            this.soundY = soundY;
            this.soundZ = soundZ;
            this.initialHealth = initialHealth;
            this.initialStatus = initialStatus;
        }

        long timeMs() { return timeMs; }
        int targetId() { return targetId; }
        double soundX() { return soundX; }
        double soundY() { return soundY; }
        double soundZ() { return soundZ; }
        float initialHealth() { return initialHealth; }
        IceSprayStatus initialStatus() { return initialStatus; }

        void noteNearMiss(String reason) {
            lastNearMiss = reason;
        }
    }

    private static final class PendingPull {
        final long firstHitMs;
        final LinkedHashSet<String> pullers = new LinkedHashSet<>();
        long lastHitMs;
        double damage;
        String source;

        PendingPull(long now, double damage, List<String> pullers, String source) {
            firstHitMs = now;
            lastHitMs = now;
            this.damage = damage;
            this.pullers.addAll(pullers);
            this.source = source;
        }
    }

    private RendTracker() {}

    public static void startSession(String reason) {
        if (!SudConfig.rendHelperEnabled) return;
        trackingActive = true;
        sessionStartMs = System.currentTimeMillis();
        lastIceSprayMs = 0L;
        lastTargetHp = -1f;
        lastTargetId = -1;
        lastTargetArrowCount = -1;
        lastRendCueMs = 0L;
        lastRendCueTargetId = -1;
        lastBackboneDamageMs = 0L;
        activeBones.clear();
        seenEntityIds.clear();
        seenBoneEntityIds.clear();
        debuggedCandidateIds.clear();
        pendingIceSprays.clear();
        pendingPull = null;
        recentIceSprayHolders.clear();
        recentPullHolders.clear();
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
        debuggedCandidateIds.clear();
        pendingIceSprays.clear();
        pendingPull = null;
        recentIceSprayHolders.clear();
        recentPullHolders.clear();
        lastTargetHp = -1f;
        lastTargetId = -1;
        lastTargetArrowCount = -1;
        lastRendCueMs = 0L;
        lastRendCueTargetId = -1;
        lastBackboneDamageMs = 0L;
        seenBoneEntityIds.clear();
        backboneRows.clear();
        pullRows.clear();
        iceSprayLine = "Waiting...";
        targetLabel = "None";
    }

    public static void stopSessionWithSummary() {
        if (trackingActive) {
            flushPendingPull();
            rejectPendingIceSprays("session ended before landing confirmation");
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
        if (isRendPullSound(soundId) && !SudConfig.devDummyMode) {
            LivingEntity target = findTarget(mc.level, mc.player);
            if (target != null) {
                double distanceSq = distanceToBoxSq(
                        target.getBoundingBox(), packet.getX(), packet.getY(), packet.getZ()
                );
                if (distanceSq <= 400.0) {
                    markRendCue(target, System.currentTimeMillis(), "sound " + soundId);
                } else {
                    debug("Rend sound cue ignored: it was " + formatDistance(Math.sqrt(distanceSq))
                            + " blocks from the target hitbox.");
                }
            } else {
                debug("Rend sound cue ignored: no target was available.");
            }
        }
        if (!soundId.contains("ender_dragon.growl")) return;

        LivingEntity target = findTarget(mc.level, mc.player);
        if (target == null) {
            debug("Ice Spray sound rejected: no target was available.");
            return;
        }

        double maxRangeSq = SudConfig.devDummyMode ? 144.0 : 900.0;
        double distanceSq = distanceToBoxSq(target.getBoundingBox(), packet.getX(), packet.getY(), packet.getZ());
        if (distanceSq > maxRangeSq) {
            debug("Ice Spray sound rejected: sound was " + formatDistance(Math.sqrt(distanceSq))
                    + " blocks outside the target candidate radius.");
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastIceSprayMs < ICE_SPRAY_COOLDOWN_MS) {
            debug("Ice Spray sound rejected: confirmation cooldown is active.");
            return;
        }
        for (IceSprayCandidate pending : pendingIceSprays) {
            if (pending.targetId() == target.getId()
                    && now - pending.timeMs() <= ICE_SPRAY_CONFIRM_WINDOW_MS) {
                debug("Ice Spray sound merged into an existing target candidate window.");
                return;
            }
        }
        if (pendingIceSprays.size() >= MAX_PENDING_ICE_SPRAYS) {
            IceSprayCandidate dropped = pendingIceSprays.removeFirst();
            debug("Ice Spray candidate rejected: pending confirmation queue was full for target "
                    + dropped.targetId() + ".");
        }
        pendingIceSprays.add(new IceSprayCandidate(
                now,
                target.getId(),
                packet.getX(),
                packet.getY(),
                packet.getZ(),
                target.getHealth(),
                IceSprayStatus.capture(target)
        ));
        debug("Ice Spray sound candidate opened for target " + target.getId()
                + " (hitbox distance " + formatDistance(Math.sqrt(distanceSq))
                + " blocks); awaiting landing evidence.");
    }

    public static void onParticlePacket(ClientboundLevelParticlesPacket packet) {
        if (!SudConfig.rendHelperEnabled || !trackingActive || pendingIceSprays.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (!mc.isSameThread() || mc.level == null) return;

        ParticleOptions particle = packet.particle();
        ParticleType<?> type = particle.getType();
        String particleId = String.valueOf(BuiltInRegistries.PARTICLE_TYPE.getKey(type));
        boolean freezeParticle = isIceSprayParticle(particle);
        long now = System.currentTimeMillis();

        Iterator<IceSprayCandidate> candidates = pendingIceSprays.iterator();
        while (candidates.hasNext()) {
            IceSprayCandidate candidate = candidates.next();
            long age = now - candidate.timeMs();
            if (age < 0L || age > ICE_SPRAY_CONFIRM_WINDOW_MS) continue;
            Entity entity = mc.level.getEntity(candidate.targetId());
            if (!(entity instanceof LivingEntity target)) {
                candidate.noteNearMiss("target entity was unavailable for particle proximity check");
                continue;
            }

            double distanceSq = distanceToBoxSq(target.getBoundingBox(), packet.x(), packet.y(), packet.z());
            if (distanceSq <= ICE_SPRAY_PARTICLE_HITBOX_MARGIN * ICE_SPRAY_PARTICLE_HITBOX_MARGIN) {
                if (freezeParticle) {
                    recordIceSpray(mc.level, candidate, now, "near-target " + particleId + " particle");
                    candidates.remove();
                    return;
                }
                candidate.noteNearMiss("unrecognized particle " + particleId + " was near the target");
            } else if (freezeParticle) {
                candidate.noteNearMiss("freeze particle " + particleId + " was "
                        + formatDistance(Math.sqrt(distanceSq)) + " blocks from the target hitbox");
            }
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

        List<ArmorStand> armorStands = new ArrayList<>();
        List<Entity> iceBlockVisuals = new ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof ArmorStand stand) {
                armorStands.add(stand);
            } else if (isIceBlockVisual(entity)) {
                iceBlockVisuals.add(entity);
            }
        }

        for (ArmorStand stand : armorStands) {
            if (seenBoneEntityIds.contains(stand.getId()) || !isBonemerangStand(stand)) continue;
            Player thrower = findNearestPlayer(level, stand.getX(), stand.getY(), stand.getZ(), 5.5);
            if (thrower != null) {
                String owner = thrower.getName().getString();
                activeBones.add(new TrackedBone(stand.getId(), owner, now));
                seenBoneEntityIds.add(stand.getId());
                debuggedCandidateIds.remove(stand.getId());
                debug("Bone thrown by " + owner + " (id=" + stand.getId() + ")");
            } else {
                debugSkipOnce(stand.getId(), "Backbone bone candidate skipped: no nearby thrower was found.");
            }
        }

        for (ArmorStand stand : armorStands) {
            int entityId = stand.getId();
            if (seenEntityIds.contains(entityId)) continue;

            if (isIceSprayStand(stand)) {
                if (target != null && confirmIceSprayFromEntity(stand, target, level, now)) {
                    seenEntityIds.add(entityId);
                    debuggedCandidateIds.remove(entityId);
                } else if (target == null) {
                    debugSkipOnce(entityId, "Ice Spray entity skipped: no target was available.");
                } else {
                    debugSkipOnce(entityId, "Ice Spray entity skipped: it did not match a pending target hit.");
                }
                continue;
            }

            if (!stand.hasCustomName() || stand.getCustomName() == null) continue;
            String rawText = stand.getCustomName().getString();
            String plainText = stripFormatting(rawText);
            Matcher matcher = DAMAGE_PATTERN.matcher(plainText);
            if (!matcher.matches() || !containsDigit(plainText)) {
                if (containsDigit(plainText)) {
                    debugSkipOnce(entityId, "Backbone candidate skipped: hologram text did not match damage format; raw=\""
                            + escapeDebugText(rawText) + "\", plain=\"" + escapeDebugText(plainText) + "\".");
                }
                continue;
            }
            if (target == null) {
                debugSkipOnce(entityId, "Backbone candidate skipped: no target was available.");
                continue;
            }

            double radiusSq = SudConfig.devDummyMode ? 36.0 : 529.0;
            if (stand.distanceToSqr(target) > radiusSq) {
                debugSkipOnce(entityId, "Backbone candidate skipped: damage hologram was outside target radius.");
                continue;
            }
            if (handleDamageHologram(entityId, level, target, matcher.group(1), now)) {
                seenEntityIds.add(entityId);
                debuggedCandidateIds.remove(entityId);
            }
        }

        for (Entity visual : iceBlockVisuals) {
            int entityId = visual.getId();
            if (seenEntityIds.contains(entityId)) continue;
            if (target != null && confirmIceSprayFromEntity(visual, target, level, now)) {
                seenEntityIds.add(entityId);
                debuggedCandidateIds.remove(entityId);
            } else if (target == null) {
                debugSkipOnce(entityId, "Ice Spray block visual skipped: no target was available.");
            } else {
                debugSkipOnce(entityId,
                        "Ice Spray block visual skipped: it was not directly above/on the target hitbox.");
            }
        }

        if (target != null) {
            if (target.getId() != lastTargetId) {
                lastTargetId = target.getId();
                lastTargetHp = target.getHealth();
                lastTargetArrowCount = target.getArrowCount();
                lastRendCueMs = 0L;
                lastRendCueTargetId = -1;
            } else {
                int arrowCount = target.getArrowCount();
                if (!SudConfig.devDummyMode && arrowCount < lastTargetArrowCount) {
                    markRendCue(target, now, "target arrow count decreased by "
                            + (lastTargetArrowCount - arrowCount));
                }

                float hp = target.getHealth();
                if (lastTargetHp > 0f && hp < lastTargetHp) {
                    float delta = lastTargetHp - hp;
                    if (!SudConfig.devDummyMode && target instanceof MagmaCube && delta > 0f) {
                        if (now - lastBackboneDamageMs <= BACKBONE_PULL_EXCLUSION_MS
                                || hasRecentBackboneImpact(now)
                                || hasPotentialBackboneCandidate(now)) {
                            debug("Kuudra HP delta ignored: Backbone impact was matched or is still in its timing window.");
                        } else if (hasRecentRendCue(target.getId(), now)) {
                            double scaledDamage = delta * KUUDRA_LAIR_HP_SCALE;
                            recordPull(level, target, scaledDamage, now, "Rend cue + HP delta");
                        } else {
                            debug("Kuudra HP delta ignored: no recent Rend cue (target arrow-count drop or Rend sound).");
                        }
                    }
                }
                lastTargetHp = hp;
                lastTargetArrowCount = arrowCount;
            }
        }

        evaluatePendingIceSprays(level, target, now);
        flushPendingPullIfExpired(now);

        if (seenEntityIds.size() > 5000) {
            seenEntityIds.clear();
            seenBoneEntityIds.clear();
            debuggedCandidateIds.clear();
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

            double distSq = ent.getBoundingBox().distanceToSqr(target.getBoundingBox());
            double hitThresholdSq = SudConfig.devDummyMode ? 4.0 : 25.0;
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

    private static boolean handleDamageHologram(
            int entityId,
            ClientLevel level,
            LivingEntity target,
            String dmgText,
            long now
    ) {
        List<TrackedBone> matchedBones = new ArrayList<>();
        for (TrackedBone bone : activeBones) {
            long age = now - bone.throwTimeMs;
            if (age < MIN_BONE_FLIGHT_MS || age > MAX_BONE_FLIGHT_MS) continue;

            if (bone.impactTimeMs > 0L) {
                if (Math.abs(now - bone.impactTimeMs) <= IMPACT_MATCH_WINDOW_MS) {
                    matchedBones.add(bone);
                }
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

            String label = String.join(" / ", new LinkedHashSet<>(owners));
            String row = label + ": " + dmgText + " (" + getElapsedFormatted() + ")";
            addBounded(backboneRows, row, 5);
            lastBackboneDamageMs = now;
            debug("Backbone -> " + row);
            matchedBones.forEach(bone -> bone.matched = true);
            activeBones.removeAll(matchedBones);
            return true;
        }

        if (hasPotentialBackboneCandidate(now)) {
            debugSkipOnce(entityId, "Backbone candidate deferred: a bone may still match its impact window.");
            return false;
        }
        if (SudConfig.devDummyMode) {
            double damage = parseDamageValue(dmgText);
            if (!Double.isFinite(damage) || damage <= 0.0) {
                debugSkipOnce(entityId, "Pull hologram skipped: damage value could not be parsed.");
                return false;
            }
            recordPull(level, target, damage, now, "dummy-holo");
            return true;
        }

        debugSkipOnce(entityId, "Backbone candidate skipped: no bone matched the impact timing window.");
        return false;
    }

    private static boolean hasPotentialBackboneCandidate(long now) {
        for (TrackedBone bone : activeBones) {
            long age = now - bone.throwTimeMs;
            if (age < 0L || age > MAX_BONE_FLIGHT_MS) continue;
            if (bone.impactTimeMs < 0L || Math.abs(now - bone.impactTimeMs) <= IMPACT_MATCH_WINDOW_MS) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasRecentBackboneImpact(long now) {
        for (TrackedBone bone : activeBones) {
            if (bone.impactTimeMs > 0L
                    && now - bone.impactTimeMs >= 0L
                    && now - bone.impactTimeMs <= BACKBONE_PULL_EXCLUSION_MS) {
                return true;
            }
        }
        return false;
    }

    private static void recordPull(ClientLevel level, LivingEntity target, double damage, long now, String source) {
        if (!Double.isFinite(damage) || damage <= 0.0) {
            debug("Pull candidate skipped: damage was not a positive finite value.");
            return;
        }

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

        if (pendingPull != null && now - pendingPull.lastHitMs > SudConfig.pullGroupingWindowMs) {
            flushPendingPull();
        }
        if (pendingPull == null) {
            if (pullers.isEmpty()) pullers.add("Unknown");
            pendingPull = new PendingPull(now, damage, pullers, source);
            debug("Pull group started [" + source + "].");
        } else {
            pendingPull.lastHitMs = now;
            pendingPull.damage += damage;
            pendingPull.source = pendingPull.source.equals(source) ? source : "grouped";
            if (!pullers.isEmpty()) {
                pendingPull.pullers.remove("Unknown");
                pendingPull.pullers.addAll(pullers);
            } else if (pendingPull.pullers.isEmpty()) {
                pendingPull.pullers.add("Unknown");
            }
        }
    }

    private static void flushPendingPullIfExpired(long now) {
        if (pendingPull != null && now - pendingPull.lastHitMs >= SudConfig.pullGroupingWindowMs) {
            flushPendingPull();
        }
    }

    private static void flushPendingPull() {
        if (pendingPull == null) return;
        PendingPull completed = pendingPull;
        pendingPull = null;
        if (completed.damage < SudConfig.minimumPullDamage) {
            debug("Pull group rejected: " + formatCompact(completed.damage)
                    + " is below the configured minimum " + formatCompact(SudConfig.minimumPullDamage) + ".");
            return;
        }

        String row = String.join(" / ", completed.pullers) + ": "
                + formatCompact(completed.damage) + " (" + getElapsedFormattedAt(completed.firstHitMs) + ")";
        addBounded(pullRows, row, 5);
        debug("Pull [" + completed.source + "] -> " + row);
    }

    private static double parseDamageValue(String value) {
        String normalized = stripFormatting(value).replace(",", "").replaceAll("\\s+", "").trim()
                .toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) return Double.NaN;
        double multiplier = 1.0;
        char suffix = normalized.charAt(normalized.length() - 1);
        if (suffix == 'k' || suffix == 'm' || suffix == 'b') {
            multiplier = switch (suffix) {
                case 'k' -> 1_000.0;
                case 'm' -> 1_000_000.0;
                default -> 1_000_000_000.0;
            };
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        try {
            return Double.parseDouble(normalized) * multiplier;
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    private static void recordIceSpray(
            ClientLevel level,
            IceSprayCandidate candidate,
            long now,
            String evidence
    ) {
        if (now - lastIceSprayMs < ICE_SPRAY_COOLDOWN_MS) {
            debug("Ice Spray candidate rejected: confirmation cooldown is active.");
            return;
        }
        lastIceSprayMs = now;

        List<String> sprayers = new ArrayList<>();
        for (Player player : level.players()) {
            if (player.distanceToSqr(candidate.soundX(), candidate.soundY(), candidate.soundZ()) > 144.0) continue;
            String name = player.getName().getString();
            Long lastHeld = recentIceSprayHolders.get(name);
            if (lastHeld != null && Math.abs(candidate.timeMs() - lastHeld) <= RECENT_HELD_WINDOW_MS) {
                if (!sprayers.contains(name)) {
                    sprayers.add(name);
                }
            }
        }

        String who = sprayers.isEmpty() ? "Unknown" : String.join(" / ", sprayers);
        iceSprayLine = who + " (" + getElapsedFormattedAt(candidate.timeMs()) + ")";
        debug("Ice Spray confirmed by " + evidence + " -> " + iceSprayLine);
    }

    private static boolean confirmIceSprayFromEntity(
            Entity visual,
            LivingEntity target,
            ClientLevel level,
            long now
    ) {
        double distanceSq = visual.getBoundingBox().distanceToSqr(target.getBoundingBox());
        boolean onTargetHitbox = isDirectlyOnTargetHitbox(visual, target);
        Iterator<IceSprayCandidate> candidates = pendingIceSprays.iterator();
        while (candidates.hasNext()) {
            IceSprayCandidate candidate = candidates.next();
            long age = now - candidate.timeMs();
            if (candidate.targetId() != target.getId()
                    || age < 0L
                    || age > ICE_SPRAY_CONFIRM_WINDOW_MS) {
                continue;
            }
            if (onTargetHitbox) {
                recordIceSpray(level, candidate, now, "ice visual directly above/on target hitbox");
                candidates.remove();
                return true;
            }
            candidate.noteNearMiss("ice visual was " + formatDistance(Math.sqrt(distanceSq))
                    + " blocks from, or not above/on, the target hitbox");
        }
        return false;
    }

    private static boolean isDirectlyOnTargetHitbox(Entity visual, LivingEntity target) {
        AABB visualBox = visual.getBoundingBox();
        AABB targetBox = target.getBoundingBox();
        boolean overlapsX = visualBox.maxX >= targetBox.minX - 0.5
                && visualBox.minX <= targetBox.maxX + 0.5;
        boolean overlapsZ = visualBox.maxZ >= targetBox.minZ - 0.5
                && visualBox.minZ <= targetBox.maxZ + 0.5;
        boolean onOrAbove = visualBox.maxY >= targetBox.minY - 0.5
                && visualBox.minY <= targetBox.maxY + ICE_SPRAY_VISUAL_ABOVE_TARGET_MAX;
        return overlapsX && overlapsZ && onOrAbove;
    }

    private static void evaluatePendingIceSprays(ClientLevel level, LivingEntity target, long now) {
        Iterator<IceSprayCandidate> candidates = pendingIceSprays.iterator();
        while (candidates.hasNext()) {
            IceSprayCandidate candidate = candidates.next();
            long age = now - candidate.timeMs();
            if (target != null && target.getId() != candidate.targetId()) {
                debug("Ice Spray candidate rejected: target changed from entity " + candidate.targetId()
                        + " before landing confirmation.");
                candidates.remove();
                continue;
            }
            if (age > ICE_SPRAY_CONFIRM_WINDOW_MS) {
                String details = candidate.lastNearMiss == null
                        ? "target health/freeze state was unchanged and no near-target freeze particle or ice entity was observed"
                        : candidate.lastNearMiss;
                debug("Ice Spray candidate rejected after " + age + " ms: no landing evidence; "
                        + details + ".");
                candidates.remove();
                continue;
            }
            if (target != null) {
                if (hasIceSprayStatusEvidence(candidate.initialStatus(), target)) {
                    recordIceSpray(level, candidate, now, "target freeze/slowness state changed");
                    candidates.remove();
                    continue;
                }
                if (candidate.initialHealth() - target.getHealth() > 0.001f) {
                    recordIceSpray(level, candidate, now, "Kuudra HP decrease of "
                            + formatDistance(candidate.initialHealth() - target.getHealth()));
                    candidates.remove();
                    continue;
                }
                if (candidate.lastNearMiss == null) {
                    candidate.noteNearMiss("target health and freeze/slowness state did not change");
                }
            }
        }
    }

    private static boolean isIceSprayParticle(ParticleOptions particle) {
        ParticleType<?> type = particle.getType();
        if (type == ParticleTypes.POOF
                || type == ParticleTypes.CLOUD
                || type == ParticleTypes.SNOWFLAKE
                || type == ParticleTypes.ITEM_SNOWBALL) {
            return true;
        }
        if (particle instanceof BlockParticleOption blockParticle) {
            return blockParticle.getState().is(Blocks.ICE)
                    || blockParticle.getState().is(Blocks.PACKED_ICE)
                    || blockParticle.getState().is(Blocks.BLUE_ICE);
        }
        if (particle instanceof ItemParticleOption itemParticle) {
            var item = itemParticle.getItem().item().value();
            return item == Items.ICE || item == Items.PACKED_ICE || item == Items.SNOWBALL;
        }
        return particle instanceof ColorParticleOption colorParticle
                && type == ParticleTypes.ENTITY_EFFECT
                && colorParticle.getBlue() > 0.5f
                && colorParticle.getBlue() > colorParticle.getRed() * 1.15f;
    }

    private static double distanceToBoxSq(AABB box, double x, double y, double z) {
        return box.distanceToSqr(new Vec3(x, y, z));
    }

    private static void markRendCue(LivingEntity target, long now, String source) {
        lastRendCueMs = now;
        lastRendCueTargetId = target.getId();
        debug("Rend pull cue detected for target " + target.getId() + " from " + source + ".");
    }

    private static boolean hasRecentRendCue(int targetId, long now) {
        return targetId == lastRendCueTargetId
                && now - lastRendCueMs >= 0L
                && now - lastRendCueMs <= REND_PULL_CUE_WINDOW_MS;
    }

    private static boolean isRendPullSound(String soundId) {
        String normalized = soundId.toLowerCase(Locale.ROOT);
        return normalized.contains("rend") || normalized.contains("pull");
    }

    private static String formatDistance(double distance) {
        return String.format(Locale.US, "%.1f", distance);
    }

    private static boolean hasIceSprayStatusEvidence(IceSprayStatus before, LivingEntity target) {
        IceSprayStatus current = IceSprayStatus.capture(target);
        return current.frozenTicks() > before.frozenTicks()
                || (!before.freezing() && current.freezing())
                || (!before.fullyFrozen() && current.fullyFrozen())
                || current.slownessTicks() > before.slownessTicks();
    }

    private static void rejectPendingIceSprays(String reason) {
        for (IceSprayCandidate candidate : pendingIceSprays) {
            debug("Ice Spray candidate rejected: " + reason + " (target " + candidate.targetId() + ").");
        }
        pendingIceSprays.clear();
    }

    private static void debugSkipOnce(int entityId, String reason) {
        if (SudConfig.debugChat && debuggedCandidateIds.add(entityId)) {
            debug(reason + " (entity " + entityId + ").");
        }
    }

    private static String getElapsedFormattedAt(long timeMs) {
        if (sessionStartMs == 0L) return "0.0s";
        double seconds = (timeMs - sessionStartMs) / 1000.0;
        return String.format(Locale.US, "+%.2fs", seconds);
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
        ItemStack hand = stand.getItemBySlot(EquipmentSlot.MAINHAND);
        ItemStack offhand = stand.getItemBySlot(EquipmentSlot.OFFHAND);
        return isIceSprayItem(head) || isIceSprayItem(hand) || isIceSprayItem(offhand);
    }

    private static boolean isIceBlockVisual(Entity entity) {
        if (entity instanceof FallingBlockEntity fallingBlock) {
            return isIceBlock(fallingBlock.getBlockState().getBlock());
        }
        if (entity instanceof Display.BlockDisplay blockDisplay) {
            return isIceBlock(blockDisplay.getBlockState().getBlock());
        }
        return entity instanceof ItemEntity itemEntity && isIceSprayItem(itemEntity.getItem());
    }

    private static boolean isIceBlock(net.minecraft.world.level.block.Block block) {
        return block == Blocks.ICE || block == Blocks.PACKED_ICE;
    }

    private static boolean isIceSprayItem(ItemStack stack) {
        return !stack.isEmpty()
                && (stack.getItem() == Items.ICE || stack.getItem() == Items.PACKED_ICE);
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

    private static String escapeDebugText(String input) {
        return input.replace("§", "\\u00A7")
                .replace("\r", "\\r")
                .replace("\n", "\\n")
                .replace("\t", "\\t");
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
