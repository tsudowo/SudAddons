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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RendTracker {
    private static final class TrackedBone {
        final int entityId;
        final String owner;
        final long boneThrowEpochMs;
        double closestDistSq = Double.MAX_VALUE;
        long impactTimeMs = -1L;
        long lastMatchedHitMs = -1L;
        double lastMatchedDamage;
        boolean nearTarget;

        TrackedBone(int entityId, String owner, long boneThrowEpochMs) {
            this.entityId = entityId;
            this.owner = owner;
            this.boneThrowEpochMs = boneThrowEpochMs;
        }
    }

    private record TargetOwnerKey(int targetId, String owner) {}

    private static final class DamageHologramCandidate {
        final int entityId;
        final int targetId;
        final String owner;
        final String rawText;
        final String plainText;
        final String damageText;
        final double damage;
        final long timeMs;
        long boneThrowEpochMs;
        final long dtFromPrevHitMs;
        final String style;
        final String rawStyle;
        final boolean critStyled;

        DamageHologramCandidate(
                int entityId,
                int targetId,
                String owner,
                String rawText,
                String plainText,
                String damageText,
                double damage,
                long timeMs,
                long boneThrowEpochMs,
                long dtFromPrevHitMs,
                DamageStyle damageStyle
        ) {
            this.entityId = entityId;
            this.targetId = targetId;
            this.owner = owner;
            this.rawText = rawText;
            this.plainText = plainText;
            this.damageText = damageText;
            this.damage = damage;
            this.timeMs = timeMs;
            this.boneThrowEpochMs = boneThrowEpochMs;
            this.dtFromPrevHitMs = dtFromPrevHitMs;
            this.style = damageStyle.style();
            this.rawStyle = damageStyle.rawStyle();
            this.critStyled = damageStyle.critStyled();
        }

        long dtFromThrowMs() {
            return boneThrowEpochMs > 0L && timeMs >= boneThrowEpochMs
                    ? timeMs - boneThrowEpochMs
                    : -1L;
        }
    }

    private static final class BoneSequence {
        final String owner;
        final int targetId;
        final double outgoingDamage;
        final long outgoingAtMs;
        final int outgoingEntityId;
        final String outgoingRawText;
        final String outgoingPlainText;
        final String outgoingDamageText;
        final long boneThrowEpochMs;
        double returnDamage;
        long returnAtMs = -1L;
        int returnEntityId = -1;

        BoneSequence(
                String owner,
                int targetId,
                double outgoingDamage,
                long outgoingAtMs,
                long boneThrowEpochMs,
                int outgoingEntityId,
                String outgoingRawText,
                String outgoingPlainText,
                String outgoingDamageText
        ) {
            this.owner = owner;
            this.targetId = targetId;
            this.outgoingDamage = outgoingDamage;
            this.outgoingAtMs = outgoingAtMs;
            this.boneThrowEpochMs = boneThrowEpochMs;
            this.outgoingEntityId = outgoingEntityId;
            this.outgoingRawText = outgoingRawText;
            this.outgoingPlainText = outgoingPlainText;
            this.outgoingDamageText = outgoingDamageText;
        }

        BoneSequence(DamageHologramCandidate outgoing) {
            this(
                    outgoing.owner,
                    outgoing.targetId,
                    outgoing.damage,
                    outgoing.timeMs,
                    outgoing.boneThrowEpochMs,
                    outgoing.entityId,
                    outgoing.rawText,
                    outgoing.plainText,
                    outgoing.damageText
            );
        }
    }

    private record BoneHitClassification(String classification, String reason) {}
    private record DamageStyle(String style, String rawStyle, boolean critStyled) {}
    private record BackboneResolutionRequest(int targetId, long timeMs, String trigger) {}
    private record KuudraBackboneAnchor(String owner, long throwEpochMs) {}
    private record ThrowAnchoredBackboneMatch(
            List<DamageHologramCandidate> boneHits,
            double ratio
    ) {}
    private record RetroBackboneMatch(
            DamageHologramCandidate outgoing,
            DamageHologramCandidate returnHit,
            DamageHologramCandidate backbone,
            double pairRatio,
            double backboneRatio,
            double score,
            long boneThrowEpochMs
    ) {}

    private static final Pattern DAMAGE_PATTERN = Pattern.compile(
            "^[^A-Za-z0-9]*([0-9][0-9,]*(?:\\.[0-9]+)?\\s*[kKmMbB]?)[^A-Za-z0-9]*$"
    );
    private static final Pattern FORMAT_STYLE_PATTERN = Pattern.compile("§([0-9a-fk-or])", Pattern.CASE_INSENSITIVE);

    private static final long MIN_BONE_FLIGHT_MS = 120L;
    private static final long MAX_BONE_FLIGHT_MS = 1800L;
    private static final long IMPACT_MATCH_WINDOW_MS = 220L;
    private static final long BONE_HIT_DEDUP_WINDOW_MS = 300L;
    private static final long BONE_RETURN_WINDOW_MS = 1800L;
    private static final long BACKBONE_POST_RETURN_MIN_MS = 250L;
    private static final long BACKBONE_POST_RETURN_MAX_MS = 2500L;
    private static final long RETRO_BACKBONE_MIN_GAP_MS = 250L;
    private static final long RETRO_BACKBONE_MAX_GAP_MS = 3000L;
    private static final long DAMAGE_HOLOGRAM_HISTORY_MS = 3000L;
    private static final long CONSUMED_HOLOGRAM_DEDUP_WINDOW_MS = 1200L;
    private static final double BONE_RETURN_MIN_RATIO = 1.5;
    private static final double BONE_RETURN_MAX_RATIO = 2.5;
    private static final long BONE_PAIR_MIN_GAP_MS = 500L;
    private static final double BONE_PAIR_MIN_RATIO = 1.85;
    private static final double BONE_PAIR_MAX_RATIO = 2.15;
    private static final long BONE_SEQUENCE_ANCHOR_LOCK_MS = 2000L;
    private static final long THROW_ANCHORED_BACKBONE_MIN_MS = 1000L;
    private static final long THROW_ANCHORED_BACKBONE_MAX_MS = 2000L;
    private static final long TICK_JITTER_PADDING_MS = 100L;
    private static final long MAX_PING_PADDING_MS = 500L;
    private static final int MAX_DAMAGE_HOLOGRAM_CANDIDATES = 64;
    private static final int MAX_DAMAGE_HISTORY_EVENTS = 128;
    private static final long ICE_SPRAY_COOLDOWN_MS = 1500L;
    private static final long ICE_SPRAY_CONFIRM_WINDOW_MS = 1300L;
    private static final double ICE_SPRAY_PARTICLE_HITBOX_MARGIN = 3.0;
    private static final double ICE_SPRAY_VISUAL_ABOVE_TARGET_MAX = 3.0;
    private static final long REND_PULL_CUE_WINDOW_MS = 900L;
    private static final long REND_PULL_HOLOGRAM_LOOKBACK_MS = 700L;
    private static final long BACKBONE_HP_SPLIT_CHECK_MS = 75L;
    private static final long RECENT_HELD_WINDOW_MS = 350L;
    private static final long RECENT_PULL_CUE_WINDOW_MS = 300L;
    private static final double MIN_BONE_DAMAGE_RATIO = 0.5;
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
    private static long lastRendCueUsedMs = 0L;
    private static long lastBackboneDamageMs = 0L;
    private static double lastBackboneDamageValue;
    private static long lastPullHologramMs;
    private static int lastPullHologramTargetId = -1;
    private static double lastPullHologramDamage;

    private static final List<TrackedBone> activeBones = new ArrayList<>();
    private static final List<BoneSequence> boneSequences = new ArrayList<>();
    private static final Deque<DamageHologramCandidate> recentDamageHolograms = new ArrayDeque<>();
    private static final Deque<DamageHologramCandidate> recentDamageHistory = new ArrayDeque<>();
    private static final Map<Integer, DamageHologramCandidate> damageHistoryByEntityId = new HashMap<>();
    private static final Map<TargetOwnerKey, Long> latestDamageHologramTimes = new HashMap<>();
    private static final Map<String, Long> recentBoneThrowEpochs = new HashMap<>();
    private static final Map<String, Long> recordedKuudraBackboneThrowEpochs = new HashMap<>();
    private static final Set<Integer> consumedBoneDamageEntityIds = new HashSet<>();
    private static final Set<Integer> resolvedBackboneEntityIds = new HashSet<>();
    private static final Set<Integer> resolvedBoneChainEntityIds = new HashSet<>();
    private static final Map<String, String> previousHeldItemNames = new HashMap<>();
    private static final Map<String, Boolean> previousSwingState = new HashMap<>();
    private static final Map<String, Boolean> previousBoneUseState = new HashMap<>();
    private static final Set<Integer> seenEntityIds = new HashSet<>();
    private static final Set<Integer> seenBoneEntityIds = new HashSet<>();
    private static final Map<Integer, Long> consumedHologramTimes = new HashMap<>();
    private static final Set<Integer> debuggedCandidateIds = new HashSet<>();
    private static final Map<String, Long> recentIceSprayHolders = new HashMap<>();
    private static final Map<String, Long> recentPullHolders = new HashMap<>();
    private static final Map<String, Long> recentPullCueActors = new HashMap<>();
    private static final List<IceSprayCandidate> pendingIceSprays = new ArrayList<>();
    private static final List<BackboneResolutionRequest> deferredBackboneResolutions = new ArrayList<>();
    private static boolean deferBackboneResolution;
    private static DamageHologramCandidate currentDamageTrace;
    private static final List<PendingPull> completedPullGroups = new ArrayList<>();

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
        long firstHitMs;
        final LinkedHashSet<String> pullers = new LinkedHashSet<>();
        long lastHitMs;
        double damage;
        double backboneReferenceDamage;
        boolean estimated;
        String source;
        final List<PullHitContribution> contributions = new ArrayList<>();

        void rebuildFromContributions() {
            firstHitMs = Long.MAX_VALUE;
            lastHitMs = 0L;
            damage = 0.0;
            backboneReferenceDamage = 0.0;
            estimated = false;
            pullers.clear();
            source = null;
            for (PullHitContribution hit : contributions) {
                firstHitMs = Math.min(firstHitMs, hit.timeMs());
                lastHitMs = Math.max(lastHitMs, hit.timeMs());
                damage += hit.damage();
                backboneReferenceDamage = Math.max(backboneReferenceDamage, hit.backboneReferenceDamage());
                estimated |= hit.source().contains("HP delta");
                pullers.addAll(hit.pullers());
                source = source == null || source.equals(hit.source()) ? hit.source() : "grouped";
            }
            if (pullers.isEmpty()) pullers.add("Unknown");
            if (source == null) source = "grouped";
        }
    }

    private record PullHitContribution(
            int entityId,
            double damage,
            List<String> pullers,
            String source,
            long timeMs,
            double backboneReferenceDamage
    ) {}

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
        lastRendCueUsedMs = 0L;
        lastBackboneDamageMs = 0L;
        lastBackboneDamageValue = 0.0;
        lastPullHologramMs = 0L;
        lastPullHologramTargetId = -1;
        lastPullHologramDamage = 0.0;
        activeBones.clear();
        boneSequences.clear();
        recentDamageHolograms.clear();
        recentDamageHistory.clear();
        damageHistoryByEntityId.clear();
        latestDamageHologramTimes.clear();
        recentBoneThrowEpochs.clear();
        recordedKuudraBackboneThrowEpochs.clear();
        consumedBoneDamageEntityIds.clear();
        resolvedBackboneEntityIds.clear();
        resolvedBoneChainEntityIds.clear();
        previousHeldItemNames.clear();
        previousSwingState.clear();
        previousBoneUseState.clear();
        currentDamageTrace = null;
        seenEntityIds.clear();
        seenBoneEntityIds.clear();
        consumedHologramTimes.clear();
        debuggedCandidateIds.clear();
        pendingIceSprays.clear();
        deferredBackboneResolutions.clear();
        deferBackboneResolution = false;
        pendingPull = null;
        completedPullGroups.clear();
        recentIceSprayHolders.clear();
        recentPullHolders.clear();
        recentPullCueActors.clear();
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
        deferredBackboneResolutions.clear();
        deferBackboneResolution = false;
        pendingPull = null;
        recentIceSprayHolders.clear();
        recentPullHolders.clear();
        recentPullCueActors.clear();
        recentDamageHolograms.clear();
        recentDamageHistory.clear();
        damageHistoryByEntityId.clear();
        latestDamageHologramTimes.clear();
        recentBoneThrowEpochs.clear();
        recordedKuudraBackboneThrowEpochs.clear();
        consumedBoneDamageEntityIds.clear();
        resolvedBackboneEntityIds.clear();
        resolvedBoneChainEntityIds.clear();
        previousHeldItemNames.clear();
        previousSwingState.clear();
        previousBoneUseState.clear();
        currentDamageTrace = null;
        lastTargetHp = -1f;
        lastTargetId = -1;
        lastTargetArrowCount = -1;
        lastRendCueMs = 0L;
        lastRendCueTargetId = -1;
        lastRendCueUsedMs = 0L;
        lastBackboneDamageMs = 0L;
        lastBackboneDamageValue = 0.0;
        lastPullHologramMs = 0L;
        lastPullHologramTargetId = -1;
        lastPullHologramDamage = 0.0;
        boneSequences.clear();
        completedPullGroups.clear();
        seenBoneEntityIds.clear();
        consumedHologramTimes.clear();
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
            if (plain.contains("KUUDRA DOWN") || plain.contains("DEFEAT")) {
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
        if (isRendPullSound(soundId)) {
            LivingEntity target = findTarget(mc.level, mc.player);
            if (target != null) {
                double distanceSq = distanceToBoxSq(
                        target.getBoundingBox(), packet.getX(), packet.getY(), packet.getZ()
                );
                if (distanceSq <= 400.0) {
                    markRendCue(mc.level, target, System.currentTimeMillis(), "sound " + soundId);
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
        // In Kuudra mode, wait until KuudraPhaseTracker confirms post-stun teleport-down arrival.
        if (!SudConfig.devDummyMode) {
            if (com.sudaddons.kuudra.KuudraPhaseTracker.isRendTrackingActive()) {
                if (!trackingActive) startSession("Teleport-down confirmed");
            } else if (trackingActive) {
                stopSession();
                return;
            }
        }
        if (!trackingActive) return;

        long now = System.currentTimeMillis();
        ClientLevel level = mc.level;
        deferredBackboneResolutions.clear();
        deferBackboneResolution = true;

        boolean boneThrowCue = updateHeldItemMemory(level, now);

        LivingEntity target = findTarget(level, mc.player);
        if (boneThrowCue && target != null) {
            resolveRecentBackboneRetroactively(target.getId(), now, "Bonemerang use/swing/item-swap cue");
        }
        if (target != null) {
            targetLabel = SudConfig.devDummyMode
                    ? "Dummy (" + target.getType().getDescription().getString() + ")"
                    : "Kuudra";
        } else {
            targetLabel = SudConfig.devDummyMode ? "No Dummy Found" : "Searching Kuudra...";
        }

        pruneCombatState(level, now);
        boolean arrowCountDecreased = target != null
                && target.getId() == lastTargetId
                && target.getArrowCount() < lastTargetArrowCount;
        int arrowCountDecrease = arrowCountDecreased
                ? lastTargetArrowCount - target.getArrowCount()
                : 0;

        List<ArmorStand> armorStands = new ArrayList<>();
        List<Entity> iceBlockVisuals = new ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof ArmorStand stand) {
                armorStands.add(stand);
            } else if (isIceBlockVisual(entity)) {
                iceBlockVisuals.add(entity);
            }
        }

        boolean boneSpawnCue = false;
        for (ArmorStand stand : armorStands) {
            if (seenBoneEntityIds.contains(stand.getId()) || !isBonemerangStand(stand)) continue;
            Player thrower = findNearestPlayer(level, stand.getX(), stand.getY(), stand.getZ(), 5.5);
            if (thrower != null) {
                String owner = thrower.getName().getString();
                activeBones.add(new TrackedBone(stand.getId(), owner, now));
                recordBoneThrowEpoch(owner, now, "visible Bonemerang armor stand " + stand.getId());
                seenBoneEntityIds.add(stand.getId());
                debuggedCandidateIds.remove(stand.getId());
                debug("Bone thrown by " + owner + " (id=" + stand.getId()
                        + ", boneThrowEpochMs=" + now + ")");
                boneSpawnCue = true;
            } else {
                debugSkipOnce(stand.getId(), "Backbone bone candidate skipped: no nearby thrower was found.");
            }
        }

        updateActiveBones(level, target, now);

        for (ArmorStand stand : armorStands) {
            int entityId = stand.getId();
            if (isDamageEntityConsumed(entityId, now, true)) continue;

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
            Component nameComponent = stand.getCustomName();
            String rawText = nameComponent.getString();
            DamageStyle damageStyle = classifyDamageStyle(nameComponent, rawText);
            String plainText = stripFormatting(rawText);
            Matcher matcher = DAMAGE_PATTERN.matcher(plainText);
            if (!matcher.matches() || !containsDigit(plainText)) {
                if (containsDigit(plainText)) {
                    createDamageTrace(level, target, entityId, rawText, plainText, plainText,
                            Double.NaN, now, false, damageStyle);
                    debugDamageRejectionOnce(
                            entityId, rawText, plainText, Double.NaN, "hologram text did not match damage format"
                    );
                    markHologramConsumed(entityId, now);
                }
                continue;
            }
            String damageText = matcher.group(1);
            double damage = parseDamageValue(damageText);
            if (!Double.isFinite(damage) || damage <= 0.0) {
                createDamageTrace(level, target, entityId, rawText, plainText, damageText,
                        damage, now, false, damageStyle);
                debugDamageClassification(entityId, rawText, plainText, damage, "rejected",
                        "numeric damage value could not be parsed");
                markHologramConsumed(entityId, now);
                continue;
            }
            if (target == null) {
                createDamageTrace(level, null, entityId, rawText, plainText, damageText,
                        damage, now, false, damageStyle);
                debugDamageRejectionOnce(entityId, rawText, plainText, damage,
                        "no target was available");
                markHologramConsumed(entityId, now);
                continue;
            }

            double radiusSq = SudConfig.devDummyMode ? 36.0 : 529.0;
            if (stand.distanceToSqr(target) > radiusSq) {
                createDamageTrace(level, target, entityId, rawText, plainText, damageText,
                        damage, now, false, damageStyle);
                debugDamageRejectionOnce(entityId, rawText, plainText, damage,
                        "damage hologram was outside the target radius");
                markHologramConsumed(entityId, now);
                continue;
            }
            DamageHologramCandidate damageCandidate = createDamageTrace(
                    level, target, entityId, rawText, plainText, damageText, damage, now, true,
                    damageStyle
            );
            if (handleDamageHologram(damageCandidate, level, target)) {
                markHologramConsumed(entityId, now);
                debuggedCandidateIds.remove(entityId);
            }
        }

        if (boneSpawnCue && target != null) {
            resolveRecentBackboneRetroactively(target.getId(), now, "Bonemerang armor-stand spawn cue");
        }
        if (arrowCountDecreased) {
            markRendCue(level, target, now,
                    "target arrow count decreased by " + arrowCountDecrease);
        }
        deferBackboneResolution = false;
        flushDeferredBackboneResolutions();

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
                float hp = target.getHealth();
                if (lastTargetHp > 0f && hp < lastTargetHp) {
                    float delta = lastTargetHp - hp;
                    if (!SudConfig.devDummyMode && target instanceof MagmaCube && delta > 0f) {
                        double scaledDamage = delta * KUUDRA_LAIR_HP_SCALE;
                        long msSinceBackbone = lastBackboneDamageMs > 0L
                                ? now - lastBackboneDamageMs
                                : -1L;
                        boolean recentRendCue = hasRecentRendCue(target.getId(), now);
                        boolean recentPullHolder = !recentRendCue
                                && hasRecentTerminatorOrBowHolder(level, target, now);
                        String cueSource = recentRendCue
                                ? "Rend cue"
                                : recentPullHolder ? "recent Terminator/bow holder" : "none";

                        if (isExactRecentBackboneHpDuplicate(scaledDamage, msSinceBackbone)) {
                            debugIgnoredKuudraHpDelta(
                                    delta, scaledDamage, cueSource, msSinceBackbone,
                                    "exact duplicate of the Backbone tick"
                            );
                        } else if (target.getId() == lastPullHologramTargetId
                                && now - lastPullHologramMs <= BACKBONE_HP_SPLIT_CHECK_MS
                                && Double.compare(scaledDamage, lastPullHologramDamage) == 0) {
                            debugIgnoredKuudraHpDelta(
                                    delta, scaledDamage, cueSource, msSinceBackbone,
                                    "exact duplicate of the recently recorded Pull tick"
                            );
                        } else {
                            KuudraBackboneAnchor backboneAnchor =
                                    findUnrecordedKuudraBackboneAnchor(now);
                            if (backboneAnchor != null) {
                                recordEstimatedKuudraBackbone(backboneAnchor, scaledDamage, now);
                            } else if (recentRendCue || recentPullHolder) {
                                recordPull(level, target, scaledDamage, now,
                                        cueSource + " + HP delta (est.)");
                                if (recentRendCue) consumeRendCue(target.getId(), now);
                                lastPullHologramMs = now;
                                lastPullHologramTargetId = target.getId();
                                lastPullHologramDamage = scaledDamage;
                            } else {
                                debugIgnoredKuudraHpDelta(
                                        delta, scaledDamage, cueSource, msSinceBackbone,
                                        "no recent Rend cue or Terminator/bow holder"
                                );
                            }
                        }
                    }
                }
                lastTargetHp = hp;
                lastTargetArrowCount = arrowCount;
            }
        }

        evaluatePendingIceSprays(level, target, now);
        flushPendingPullIfExpired(now);
        currentDamageTrace = null;

        if (seenEntityIds.size() > 5000) {
            seenEntityIds.clear();
            consumedHologramTimes.clear();
        }
        if (seenBoneEntityIds.size() > 5000) {
            seenBoneEntityIds.clear();
        }
        if (debuggedCandidateIds.size() > 5000) {
            debuggedCandidateIds.clear();
        }
    }

    private static KuudraBackboneAnchor findUnrecordedKuudraBackboneAnchor(long now) {
        long padding = getTimingPaddingMs();
        KuudraBackboneAnchor best = null;
        for (Map.Entry<String, Long> entry : recentBoneThrowEpochs.entrySet()) {
            long throwEpochMs = entry.getValue();
            if (timingCorridorScore(
                    now - throwEpochMs,
                    THROW_ANCHORED_BACKBONE_MIN_MS,
                    THROW_ANCHORED_BACKBONE_MAX_MS,
                    padding
            ) <= 0.0 || Objects.equals(
                    recordedKuudraBackboneThrowEpochs.get(entry.getKey()), throwEpochMs
            )) {
                continue;
            }
            if (best == null || throwEpochMs > best.throwEpochMs()) {
                best = new KuudraBackboneAnchor(entry.getKey(), throwEpochMs);
            }
        }
        for (TrackedBone bone : activeBones) {
            long throwEpochMs = bone.boneThrowEpochMs;
            if (timingCorridorScore(
                    now - throwEpochMs,
                    THROW_ANCHORED_BACKBONE_MIN_MS,
                    THROW_ANCHORED_BACKBONE_MAX_MS,
                    padding
            ) <= 0.0 || Objects.equals(
                    recordedKuudraBackboneThrowEpochs.get(bone.owner), throwEpochMs
            )) {
                continue;
            }
            if (best == null || throwEpochMs > best.throwEpochMs()) {
                best = new KuudraBackboneAnchor(bone.owner, throwEpochMs);
            }
        }
        return best;
    }

    private static void recordEstimatedKuudraBackbone(
            KuudraBackboneAnchor anchor,
            double damage,
            long now
    ) {
        recordedKuudraBackboneThrowEpochs.put(anchor.owner(), anchor.throwEpochMs());
        lastBackboneDamageMs = now;
        lastBackboneDamageValue = damage;
        debug("Estimated bone hit excluded from Pulls: owner=" + anchor.owner()
                + ", scaledDamage=" + formatCompact(damage)
                + ", dtFromThrowMs=" + (now - anchor.throwEpochMs()) + ".");
    }

    private static boolean isExactRecentBackboneHpDuplicate(
            double scaledDamage,
            long msSinceBackbone
    ) {
        return msSinceBackbone >= 0L
                && msSinceBackbone <= BACKBONE_HP_SPLIT_CHECK_MS
                && Double.compare(scaledDamage, lastBackboneDamageValue) == 0;
    }

    private static boolean hasRecentTerminatorOrBowHolder(
            ClientLevel level,
            LivingEntity target,
            long now
    ) {
        for (Player player : level.players()) {
            if (player.distanceToSqr(target) > 256.0) continue;
            String name = player.getName().getString();
            Long heldAt = recentPullHolders.get(name);
            String itemName = previousHeldItemNames.getOrDefault(name, "");
            if (heldAt != null
                    && now >= heldAt
                    && now - heldAt <= RECENT_HELD_WINDOW_MS
                    && (itemName.contains("terminator") || itemName.contains("bow"))) {
                return true;
            }
        }
        return false;
    }

    private static void debugIgnoredKuudraHpDelta(
            double hpDelta,
            double scaledDamage,
            String cueSource,
            long msSinceBackbone,
            String reason
    ) {
        debug("Kuudra HP delta ignored: " + reason
                + "; hpDelta=" + formatDistance(hpDelta)
                + ", scaledDamage=" + formatCompact(scaledDamage)
                + ", cueSource=" + cueSource
                + ", msSinceBackbone=" + msSinceBackbone + ".");
    }

    private static boolean updateHeldItemMemory(ClientLevel level, long now) {
        boolean boneThrowCue = false;
        for (Player player : level.players()) {
            String name = player.getName().getString();
            ItemStack held = player.getMainHandItem();
            String itemName = held.isEmpty()
                    ? ""
                    : stripFormatting(held.getHoverName().getString()).toLowerCase(Locale.ROOT);
            if (itemName.contains("ice spray")) {
                recentIceSprayHolders.put(name, now);
            }
            boolean isPullItem = !itemName.contains("bonemerang")
                    && (itemName.contains("terminator")
                    || itemName.contains("halberd")
                    || itemName.contains("bow"));
            if (isPullItem) {
                recentPullHolders.put(name, now);
                if (player.isSwinging() || player.isUsingItem()) {
                    recentPullCueActors.put(name, now);
                }
            }

            String previousItem = previousHeldItemNames.put(name, itemName);
            boolean boneHeld = itemName.contains("bonemerang");
            boolean switchedToBone = boneHeld
                    && (previousItem == null || !previousItem.contains("bonemerang"));
            ItemStack useItem = player.getUseItem();
            boolean usingBone = player.isUsingItem()
                    && !useItem.isEmpty()
                    && stripFormatting(useItem.getHoverName().getString())
                        .toLowerCase(Locale.ROOT).contains("bonemerang");
            boolean wasUsingBone = previousBoneUseState.getOrDefault(name, false);
            previousBoneUseState.put(name, usingBone);

            boolean swinging = player.isSwinging();
            boolean wasSwinging = previousSwingState.getOrDefault(name, false);
            previousSwingState.put(name, swinging);
            boolean boneSwing = boneHeld && swinging && !wasSwinging;
            if (switchedToBone || (usingBone && !wasUsingBone) || boneSwing) {
                boneThrowCue |= recordBoneThrowEpoch(name, now, switchedToBone
                        ? "Bonemerang item swap"
                        : usingBone && !wasUsingBone ? "Bonemerang use" : "Bonemerang swing");
            }
        }
        return boneThrowCue;
    }

    private static boolean recordBoneThrowEpoch(String owner, long now, String source) {
        Long previousThrowMs = recentBoneThrowEpochs.get(owner);
        if (previousThrowMs != null
                && now >= previousThrowMs
                && now - previousThrowMs < BONE_SEQUENCE_ANCHOR_LOCK_MS) {
            debug("Bonemerang throw anchor ignored for " + owner + ": " + source
                    + " arrived " + (now - previousThrowMs)
                    + " ms into the locked bone sequence.");
            return false;
        }
        recentBoneThrowEpochs.put(owner, now);
        debug("Bonemerang throw anchor recorded for " + owner + ": boneThrowEpochMs="
                + now + " from " + source + ".");
        return true;
    }

    private static void updateActiveBones(ClientLevel level, LivingEntity target, long now) {
        boolean returnOrImpactCue = false;
        Iterator<TrackedBone> it = activeBones.iterator();
        while (it.hasNext()) {
            TrackedBone bone = it.next();
            if (now - bone.boneThrowEpochMs > MAX_BONE_FLIGHT_MS + 400L) {
                it.remove();
                continue;
            }
            if (target == null) continue;

            Entity ent = level.getEntity(bone.entityId);
            if (ent == null || ent.isRemoved()) {
                if (bone.impactTimeMs < 0L) {
                    bone.impactTimeMs = now;
                    returnOrImpactCue = true;
                }
                bone.nearTarget = false;
                continue;
            }

            double distSq = ent.getBoundingBox().distanceToSqr(target.getBoundingBox());
            double hitThresholdSq = SudConfig.devDummyMode ? 4.0 : 25.0;
            bone.closestDistSq = Math.min(bone.closestDistSq, distSq);
            boolean nearTarget = distSq <= hitThresholdSq;
            if (nearTarget && !bone.nearTarget) {
                bone.impactTimeMs = now;
                returnOrImpactCue = true;
            }
            bone.nearTarget = nearTarget;
        }
        if (returnOrImpactCue && target != null) {
            resolveRecentBackboneRetroactively(
                    target.getId(), now, "Bonemerang return/impact cue"
            );
        }
    }

    private static DamageHologramCandidate createDamageTrace(
            ClientLevel level,
            LivingEntity target,
            int entityId,
            String rawText,
            String plainText,
            String damageText,
            double damage,
            long now,
            boolean updateLatest,
            DamageStyle damageStyle
    ) {
        String owner = "Unknown";
        int targetId = -1;
        if (target != null) {
            targetId = target.getId();
            Player nearest = findNearestPlayer(
                    level, target.getX(), target.getY(), target.getZ(), 16.0
            );
            if (nearest != null) {
                owner = nearest.getName().getString();
            }
        }
        long latestThrowEpochMs = 0L;
        for (Map.Entry<String, Long> entry : recentBoneThrowEpochs.entrySet()) {
            long throwTime = entry.getValue();
            if (throwTime <= now && now - throwTime <= DAMAGE_HOLOGRAM_HISTORY_MS
                    && throwTime > latestThrowEpochMs) {
                latestThrowEpochMs = throwTime;
                owner = entry.getKey();
            }
        }

        if (updateLatest) {
            DamageHologramCandidate existing = damageHistoryByEntityId.get(entityId);
            if (existing != null
                    && existing.targetId == targetId
                    && now - existing.timeMs <= DAMAGE_HOLOGRAM_HISTORY_MS) {
                currentDamageTrace = existing;
                return existing;
            }
        }

        TargetOwnerKey key = new TargetOwnerKey(targetId, owner);
        long previousHitMs = latestDamageHologramTimes.getOrDefault(key, 0L);
        long dtFromPrevHitMs = previousHitMs > 0L ? now - previousHitMs : -1L;
        long throwEpochMs = recentBoneThrowEpochs.getOrDefault(owner, 0L);
        if (throwEpochMs <= 0L
                || now < throwEpochMs
                || now - throwEpochMs > DAMAGE_HOLOGRAM_HISTORY_MS) {
            throwEpochMs = 0L;
        }

        DamageHologramCandidate candidate = new DamageHologramCandidate(
                entityId,
                targetId,
                owner,
                rawText,
                plainText,
                damageText,
                damage,
                now,
                throwEpochMs,
                dtFromPrevHitMs,
                damageStyle
        );
        currentDamageTrace = candidate;
        if (updateLatest && targetId >= 0) {
            latestDamageHologramTimes.put(key, now);
            recentDamageHistory.addLast(candidate);
            damageHistoryByEntityId.put(entityId, candidate);
            while (recentDamageHistory.size() > MAX_DAMAGE_HISTORY_EVENTS) {
                DamageHologramCandidate removed = recentDamageHistory.removeFirst();
                damageHistoryByEntityId.remove(removed.entityId, removed);
                consumedBoneDamageEntityIds.remove(removed.entityId);
                resolvedBackboneEntityIds.remove(removed.entityId);
                resolvedBoneChainEntityIds.remove(removed.entityId);
            }
        }
        return candidate;
    }

    private static boolean handleDamageHologram(
            DamageHologramCandidate event,
            ClientLevel level,
            LivingEntity target
    ) {
        int targetId = target.getId();
        long now = event.timeMs;
        double damage = event.damage;

        if (isDamageEntityConsumed(event.entityId, now, true)) return true;

        if (!event.critStyled) {
            if (hasRecentRendCue(targetId, now)) {
                recordPull(level, target, damage, now, "Rend cue + non-crit damage hologram",
                        event.entityId);
                consumeRendCue(targetId, now);
                lastPullHologramMs = now;
                lastPullHologramTargetId = targetId;
                lastPullHologramDamage = damage;
                debugDamageClassification(event, "pull",
                        "recent Rend cue matched a non-crit hologram; excluded from Backbone classification");
            } else {
                retainDamageHologramCandidate(event);
                debugDamageClassification(event, "rejected",
                        "non-crit hologram retained briefly for a possible subsequent Rend cue");
            }
            return true;
        }

        List<BoneSequence> completedChains = findBackboneFinalChains(event, targetId);
        if (!completedChains.isEmpty()) {
            LinkedHashSet<String> owners = new LinkedHashSet<>();
            List<String> chainTiming = new ArrayList<>();
            for (BoneSequence sequence : completedChains) {
                owners.add(sequence.owner);
                resolvedBoneChainEntityIds.add(sequence.outgoingEntityId);
                resolvedBoneChainEntityIds.add(sequence.returnEntityId);
                chainTiming.add(sequence.owner + " dtFromThrowMs="
                        + (sequence.boneThrowEpochMs > 0L
                            ? now - sequence.boneThrowEpochMs
                            : -1L)
                        + ", dtFromPrevHitMs=" + (now - sequence.returnAtMs));
                consumeBoneDamageEntity(sequence.outgoingEntityId, now);
                consumeBoneDamageEntity(sequence.returnEntityId, now);
            }
            boneSequences.removeAll(completedChains);
            double reference = completedChains.stream()
                    .mapToDouble(sequence -> sequence.returnDamage)
                    .max()
                    .orElse(0.0);
            recordBackboneEntity(event, owners, now,
                    "followed an outgoing/return chain; damage/return="
                            + formatDistance(damage / reference)
                            + ", owners=" + String.join(" / ", owners)
                            + ", timing=" + String.join("; ", chainTiming),
                    "forward");
            return true;
        }

        ThrowAnchoredBackboneMatch throwAnchoredMatch =
                findThrowAnchoredBackboneMatch(event, targetId);
        if (throwAnchoredMatch != null) {
            for (DamageHologramCandidate boneHit : throwAnchoredMatch.boneHits()) {
                resolvedBoneChainEntityIds.add(boneHit.entityId);
                consumeBoneDamageEntity(boneHit.entityId, now);
            }
            List<String> owners = throwAnchoredMatch.boneHits().stream()
                    .map(hit -> hit.owner)
                    .distinct()
                    .toList();
            String timing = "dtFromThrowMs=" + event.dtFromThrowMs()
                    + ", dtFromPrevHitMs=" + event.dtFromPrevHitMs
                    + ", referenceRatio=" + formatDistance(throwAnchoredMatch.ratio())
                    + ", referenceHits=" + throwAnchoredMatch.boneHits().stream()
                        .map(hit -> hit.entityId + ":" + formatCompact(hit.damage))
                        .toList();
            for (int i = 0; i < throwAnchoredMatch.boneHits().size(); i++) {
                DamageHologramCandidate boneHit = throwAnchoredMatch.boneHits().get(i);
                debugDamageClassification(boneHit, i == 0 ? "ignored-bone-out" : "ignored-bone-return",
                        "matched the throw-anchored Backbone fallback; " + timing);
            }
            recordBackboneEntity(event, owners, now,
                    "throw-anchored timing corridor matched preceding Bonemerang damage; " + timing,
                    "throw-anchored");
            return true;
        }

        if (hasRecentRendCue(targetId, now)) {
            resolveRecentBackboneRetroactively(targetId, now, "Pull cue");
            if (resolvedBackboneEntityIds.contains(event.entityId)) return true;
        }

        List<TrackedBone> matchedBones = new ArrayList<>();
        List<TrackedBone> duplicateBones = new ArrayList<>();
        for (TrackedBone bone : activeBones) {
            long age = now - bone.boneThrowEpochMs;
            if (age < MIN_BONE_FLIGHT_MS || age > MAX_BONE_FLIGHT_MS) continue;
            if (bone.impactTimeMs <= 0L
                    || Math.abs(now - bone.impactTimeMs) > IMPACT_MATCH_WINDOW_MS) continue;

            boolean duplicateWindow = bone.lastMatchedHitMs >= 0L
                    && now - bone.lastMatchedHitMs < BONE_HIT_DEDUP_WINDOW_MS;
            if (duplicateWindow && isSameDamage(bone.lastMatchedDamage, damage)) {
                duplicateBones.add(bone);
            } else {
                matchedBones.add(bone);
            }
        }

        if (matchedBones.isEmpty() && !duplicateBones.isEmpty()) {
            consumedBoneDamageEntityIds.add(event.entityId);
            debugDamageClassification(event, "ignored-bone-return",
                    "same damage repeated within the Bonemerang hologram dedup window");
            return true;
        }
        if (!matchedBones.isEmpty()) {
            LinkedHashSet<String> owners = new LinkedHashSet<>();
            List<String> sequenceDetails = new ArrayList<>();
            boolean returnHit = false;
            for (TrackedBone bone : matchedBones) {
                if (!owners.add(bone.owner)) continue;
                BoneHitClassification classification = classifyBoneHit(bone, event);
                returnHit |= classification.classification().equals("ignored-bone-return");
                sequenceDetails.add(bone.owner + ": " + classification.reason()
                        + ", dtFromThrowMs=" + (now - bone.boneThrowEpochMs)
                        + ", dtFromPrevHitMs=" + event.dtFromPrevHitMs);
            }
            for (TrackedBone bone : matchedBones) {
                bone.lastMatchedHitMs = now;
                bone.lastMatchedDamage = damage;
            }
            consumedBoneDamageEntityIds.add(event.entityId);
            debugDamageClassification(event,
                    returnHit ? "ignored-bone-return" : "ignored-bone-out",
                    String.join("; ", sequenceDetails)
            );
            return true;
        }

        List<BoneSequence> returnedChains = matchUntrackedBoneReturn(event, targetId);
        if (!returnedChains.isEmpty()) {
            List<String> details = new ArrayList<>();
            LinkedHashSet<String> owners = new LinkedHashSet<>();
            for (BoneSequence sequence : returnedChains) {
                sequence.returnDamage = damage;
                sequence.returnAtMs = now;
                sequence.returnEntityId = event.entityId;
                owners.add(sequence.owner);
                details.add(sequence.owner + " ratio="
                        + formatDistance(damage / sequence.outgoingDamage)
                        + ", dtFromThrowMs=" + (sequence.boneThrowEpochMs > 0L
                            ? now - sequence.boneThrowEpochMs
                            : -1L)
                        + ", dtFromPrevHitMs=" + (now - sequence.outgoingAtMs));
            }
            consumedBoneDamageEntityIds.add(event.entityId);
            debugDamageClassification(event, "ignored-bone-return",
                    "tracked outgoing/return ratio matched without an active projectile entity; owners="
                            + String.join(" / ", owners) + ", " + String.join("; ", details));
            return true;
        }

        DamagePairMatch pairMatch = matchRollingBonePair(event);
        if (pairMatch != null) {
            return true;
        }

        if (hasPotentialBackboneCandidate(now)) {
            retainDamageHologramCandidate(event);
            debugDamageRejectionOnce(event,
                    "a tracked bone is still inside its impact window");
            return false;
        }

        retainDamageHologramCandidate(event);

        debugDamageClassification(event, "rejected",
                hasRecentRendCue(targetId, now)
                        ? "crit/overload hologram was not routed to Pulls and no Backbone chain matched"
                        : "unmatched hologram retained in the rolling Bonemerang candidate window");
        return true;
    }

    private record DamagePairMatch(
            DamageHologramCandidate outgoing,
            double ratio,
            double score,
            long dtFromPrevHitMs,
            long dtFromThrowMs,
            long paddingMs
    ) {}

    private static void retainDamageHologramCandidate(DamageHologramCandidate event) {
        recentDamageHolograms.removeIf(candidate -> candidate.entityId == event.entityId);
        recentDamageHolograms.addLast(event);
        while (recentDamageHolograms.size() > MAX_DAMAGE_HOLOGRAM_CANDIDATES) {
            recentDamageHolograms.removeFirst();
        }
    }

    private static ThrowAnchoredBackboneMatch findThrowAnchoredBackboneMatch(
            DamageHologramCandidate event,
            int targetId
    ) {
        long throwEpochMs = event.boneThrowEpochMs;
        long dtFromThrowMs = event.dtFromThrowMs();
        long padding = getTimingPaddingMs();
        if (throwEpochMs <= 0L
                || timingCorridorScore(
                        dtFromThrowMs,
                        THROW_ANCHORED_BACKBONE_MIN_MS,
                        THROW_ANCHORED_BACKBONE_MAX_MS,
                        padding
                ) <= 0.0) {
            return null;
        }

        long earliestBoneHitMs = throwEpochMs - padding;
        long latestBoneHitMs = event.timeMs - BONE_PAIR_MIN_GAP_MS;
        List<DamageHologramCandidate> priorHits = recentDamageHistory.stream()
                .filter(candidate -> candidate != event
                        && candidate.targetId == targetId
                        && candidate.owner.equals(event.owner)
                        && candidate.critStyled
                        && candidate.timeMs >= earliestBoneHitMs
                        && candidate.timeMs <= latestBoneHitMs
                        && candidate.timeMs < event.timeMs
                        && !resolvedBackboneEntityIds.contains(candidate.entityId))
                .toList();

        double minimumRatio = Math.max(2.0, MIN_BONE_DAMAGE_RATIO);
        DamageHologramCandidate knownBoneHit = priorHits.stream()
                .filter(candidate -> consumedBoneDamageEntityIds.contains(candidate.entityId)
                        || resolvedBoneChainEntityIds.contains(candidate.entityId))
                .filter(candidate -> event.damage / candidate.damage >= minimumRatio)
                .max(Comparator.comparingDouble(candidate -> candidate.damage))
                .orElse(null);
        if (knownBoneHit != null) {
            return new ThrowAnchoredBackboneMatch(
                    List.of(knownBoneHit), event.damage / knownBoneHit.damage
            );
        }

        ThrowAnchoredBackboneMatch best = null;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (DamageHologramCandidate returnHit : priorHits) {
            for (DamageHologramCandidate outgoing : priorHits) {
                if (outgoing.timeMs >= returnHit.timeMs || outgoing.damage <= 0.0
                        || returnHit.damage <= 0.0) {
                    continue;
                }
                long pairGapMs = returnHit.timeMs - outgoing.timeMs;
                double pairTimingScore = timingCorridorScore(
                        pairGapMs, BONE_PAIR_MIN_GAP_MS, BONE_RETURN_WINDOW_MS, padding
                );
                double pairRatio = returnHit.damage / outgoing.damage;
                double finalRatio = event.damage / returnHit.damage;
                if (pairTimingScore <= 0.0
                        || pairRatio < BONE_PAIR_MIN_RATIO
                        || pairRatio > BONE_PAIR_MAX_RATIO
                        || finalRatio < minimumRatio) {
                    continue;
                }
                double score = pairTimingScore
                        - Math.abs(pairRatio - 2.0) / (BONE_PAIR_MAX_RATIO - 2.0);
                if (score > bestScore) {
                    bestScore = score;
                    best = new ThrowAnchoredBackboneMatch(
                            List.of(outgoing, returnHit), finalRatio
                    );
                }
            }
        }
        if (best != null) return best;
        if (!event.critStyled || hasRecentRendCue(targetId, event.timeMs)) return null;

        DamageHologramCandidate singleHitReference = recentDamageHistory.stream()
                .filter(candidate -> candidate != event
                        && candidate.targetId == targetId
                        && candidate.owner.equals(event.owner)
                        && candidate.critStyled
                        && candidate.damage > 0.0
                        && candidate.timeMs >= earliestBoneHitMs
                        && candidate.timeMs <= event.timeMs - 250L
                        && !resolvedBackboneEntityIds.contains(candidate.entityId))
                .filter(candidate -> event.damage / candidate.damage >= minimumRatio)
                .max(Comparator.comparingDouble(candidate -> candidate.damage))
                .orElse(null);
        if (singleHitReference == null) return null;
        return new ThrowAnchoredBackboneMatch(
                List.of(singleHitReference), event.damage / singleHitReference.damage
        );
    }

    private static DamagePairMatch matchRollingBonePair(DamageHologramCandidate event) {
        DamagePairMatch best = null;
        long padding = getTimingPaddingMs();
        for (DamageHologramCandidate candidate : recentDamageHolograms) {
            if (candidate.targetId != event.targetId || !candidate.owner.equals(event.owner)) continue;
            long dtFromPrevHit = event.timeMs - candidate.timeMs;
            double intervalScore = timingCorridorScore(
                    dtFromPrevHit, BONE_PAIR_MIN_GAP_MS, BONE_RETURN_WINDOW_MS, padding
            );
            if (intervalScore <= 0.0) continue;

            double ratio = event.damage / candidate.damage;
            if (ratio < BONE_PAIR_MIN_RATIO || ratio > BONE_PAIR_MAX_RATIO) continue;
            double ratioScore = 1.0 - Math.abs(ratio - 2.0) / (BONE_PAIR_MAX_RATIO - 2.0);
            long throwEpochMs = candidate.boneThrowEpochMs > 0L
                    ? candidate.boneThrowEpochMs
                    : event.boneThrowEpochMs;
            long dtFromThrow = throwEpochMs > 0L ? event.timeMs - throwEpochMs : -1L;
            double throwScore = dtFromThrow < 0L
                    ? intervalScore
                    : timingCorridorScore(
                            dtFromThrow,
                            MIN_BONE_FLIGHT_MS,
                            MAX_BONE_FLIGHT_MS + BONE_RETURN_WINDOW_MS,
                            padding
                    );
            double score = ratioScore * 0.6 + intervalScore * 0.25 + throwScore * 0.15;
            if (best == null || score > best.score()) {
                candidate.boneThrowEpochMs = throwEpochMs;
                best = new DamagePairMatch(
                        candidate, ratio, score, dtFromPrevHit, dtFromThrow, padding
                );
            }
        }

        if (best == null) return null;
        recentDamageHolograms.remove(best.outgoing());
        BoneSequence sequence = new BoneSequence(best.outgoing());
        sequence.returnDamage = event.damage;
        sequence.returnAtMs = event.timeMs;
        sequence.returnEntityId = event.entityId;
        boneSequences.add(sequence);
        consumedBoneDamageEntityIds.add(best.outgoing().entityId);
        consumedBoneDamageEntityIds.add(event.entityId);
        debugDamageClassification(best.outgoing(), "ignored-bone-out",
                "rolling hologram pair opened; return/outgoing="
                        + formatDistance(best.ratio()) + ", dtFromPrevHitMs="
                        + (event.timeMs - best.outgoing().timeMs)
                        + ", dtFromThrowMs=" + best.outgoing().dtFromThrowMs()
                        + ", timingScore=" + formatDistance(best.score())
                        + ", pingPaddingMs=" + best.paddingMs());
        debugDamageClassification(event, "ignored-bone-return",
                "rolling hologram pair opened; return/outgoing=" + formatDistance(best.ratio())
                        + ", dtFromPrevHitMs=" + best.dtFromPrevHitMs()
                        + ", dtFromThrowMs=" + best.dtFromThrowMs()
                        + ", timingScore=" + formatDistance(best.score())
                        + ", pingPaddingMs=" + best.paddingMs());
        debug("Fallback Bonemerang chain opened: outgoing entity=" + best.outgoing().entityId
                + " damage=" + best.outgoing().damageText + ", return entity=" + event.entityId
                + " damage=" + event.damageText + ", ratio=" + formatDistance(best.ratio())
                + ", target=" + event.targetId + ", owner=" + event.owner + ".");
        return best;
    }

    private static long getTimingPaddingMs() {
        long pingMs = 0L;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.getConnection() != null) {
            var playerInfo = mc.getConnection().getPlayerInfo(mc.player.getUUID());
            if (playerInfo != null) {
                pingMs = Math.max(0, playerInfo.getLatency());
            }
        }
        return TICK_JITTER_PADDING_MS + Math.min(MAX_PING_PADDING_MS, pingMs);
    }

    private static double timingCorridorScore(long value, long min, long max, long padding) {
        if (value < min - padding || value > max + padding) return 0.0;
        if (value >= min && value <= max) return 1.0;
        if (value < min) {
            return padding == 0L ? 0.0 : 1.0 - (double) (min - value) / padding;
        }
        return padding == 0L ? 0.0 : 1.0 - (double) (value - max) / padding;
    }

    private static List<BoneSequence> matchUntrackedBoneReturn(
            DamageHologramCandidate event,
            int targetId
    ) {
        List<BoneSequence> matches = new ArrayList<>();
        for (BoneSequence sequence : boneSequences) {
            if (sequence.targetId != targetId) continue;
            long age = event.timeMs - sequence.outgoingAtMs;
            if (sequence.returnAtMs >= 0L || age < 0L || age > BONE_RETURN_WINDOW_MS) {
                continue;
            }
            double ratio = event.damage / sequence.outgoingDamage;
            if (ratio >= BONE_RETURN_MIN_RATIO && ratio <= BONE_RETURN_MAX_RATIO) {
                matches.add(sequence);
            }
        }
        return matches;
    }

    private static BoneHitClassification classifyBoneHit(
            TrackedBone bone,
            DamageHologramCandidate event
    ) {
        BoneSequence outgoing = null;
        for (BoneSequence sequence : boneSequences) {
            if (!sequence.owner.equals(bone.owner)
                    || sequence.targetId != event.targetId
                    || sequence.returnAtMs >= 0L
                    || event.timeMs - sequence.outgoingAtMs < 0L
                    || event.timeMs - sequence.outgoingAtMs > BONE_RETURN_WINDOW_MS) {
                continue;
            }
            if (outgoing == null || sequence.outgoingAtMs > outgoing.outgoingAtMs) {
                outgoing = sequence;
            }
        }

        if (outgoing != null && outgoing.outgoingDamage > 0.0) {
            double ratio = event.damage / outgoing.outgoingDamage;
            if (ratio >= BONE_RETURN_MIN_RATIO && ratio <= BONE_RETURN_MAX_RATIO) {
                outgoing.returnDamage = event.damage;
                outgoing.returnAtMs = event.timeMs;
                outgoing.returnEntityId = event.entityId;
                return new BoneHitClassification(
                        "ignored-bone-return",
                        "return damage/outgoing damage=" + formatDistance(ratio)
                                + " within the Bonemerang return window"
                );
            }
            boneSequences.add(new BoneSequence(
                    bone.owner, event.targetId, event.damage, event.timeMs, bone.boneThrowEpochMs,
                    event.entityId, event.rawText, event.plainText, event.damageText
            ));
            return new BoneHitClassification(
                    "ignored-bone-out",
                    "return ratio " + formatDistance(ratio)
                            + " was outside the expected range; began a new outgoing sequence"
            );
        }

        boneSequences.add(new BoneSequence(
                bone.owner, event.targetId, event.damage, event.timeMs, bone.boneThrowEpochMs,
                event.entityId, event.rawText, event.plainText, event.damageText
        ));
        return new BoneHitClassification("ignored-bone-out", "first hit in a Bonemerang sequence");
    }

    private static boolean isSameDamage(double previousDamage, double damage) {
        return previousDamage > 0.0
                && Math.abs(previousDamage - damage) <= Math.max(1.0, previousDamage * 0.02);
    }

    private static List<BoneSequence> findBackboneFinalChains(
            DamageHologramCandidate event,
            int targetId
    ) {
        List<BoneSequence> matches = new ArrayList<>();
        for (BoneSequence sequence : boneSequences) {
            if (sequence.targetId != targetId || sequence.returnAtMs < 0L) continue;
            long dtFromPrevHit = event.timeMs - sequence.returnAtMs;
            long padding = getTimingPaddingMs();
            double previousHitScore = timingCorridorScore(
                    dtFromPrevHit,
                    BACKBONE_POST_RETURN_MIN_MS,
                    BACKBONE_POST_RETURN_MAX_MS,
                    padding
            );
            if (previousHitScore <= 0.0) continue;

            long dtFromThrow = sequence.boneThrowEpochMs > 0L
                    ? event.timeMs - sequence.boneThrowEpochMs
                    : -1L;
            double throwScore = previousHitScore;
            if (dtFromThrow >= 0L) {
                long returnFromThrow = sequence.returnAtMs - sequence.boneThrowEpochMs;
                throwScore = timingCorridorScore(
                        dtFromThrow,
                        returnFromThrow + BACKBONE_POST_RETURN_MIN_MS,
                        returnFromThrow + BACKBONE_POST_RETURN_MAX_MS,
                        padding
                );
            }
            double timingScore = dtFromThrow >= 0L
                    ? previousHitScore * 0.7 + throwScore * 0.3
                    : previousHitScore;
            double minimumRatio = Math.max(2.0, MIN_BONE_DAMAGE_RATIO);
            if (timingScore >= 0.2
                    && sequence.returnDamage > 0.0
                    && event.damage / sequence.returnDamage >= minimumRatio) {
                matches.add(sequence);
            }
        }
        return matches;
    }

    private static int resolveRecentBackboneRetroactively(int targetId, long now, String trigger) {
        if (deferBackboneResolution) {
            boolean alreadyQueued = deferredBackboneResolutions.stream().anyMatch(request ->
                    request.targetId() == targetId && request.trigger().equals(trigger));
            if (!alreadyQueued) {
                deferredBackboneResolutions.add(new BackboneResolutionRequest(targetId, now, trigger));
            }
            return 0;
        }
        int resolvedCount = 0;
        long padding = getTimingPaddingMs();
        while (resolvedCount < 4) {
            RetroBackboneMatch match = findRetroBackboneMatch(targetId, now, padding);
            if (match == null) break;

            DamageHologramCandidate outgoing = match.outgoing();
            DamageHologramCandidate returnHit = match.returnHit();
            DamageHologramCandidate backbone = match.backbone();
            if (match.boneThrowEpochMs() > 0L) {
                if (outgoing.timeMs >= match.boneThrowEpochMs()) {
                    outgoing.boneThrowEpochMs = match.boneThrowEpochMs();
                }
                if (returnHit.timeMs >= match.boneThrowEpochMs()) {
                    returnHit.boneThrowEpochMs = match.boneThrowEpochMs();
                }
                if (backbone.timeMs >= match.boneThrowEpochMs()) {
                    backbone.boneThrowEpochMs = match.boneThrowEpochMs();
                }
            }

            long dtFromThrow = match.boneThrowEpochMs() > 0L
                    && backbone.timeMs >= match.boneThrowEpochMs()
                    ? backbone.timeMs - match.boneThrowEpochMs()
                    : -1L;
            long dtFromPrevHit = backbone.timeMs - returnHit.timeMs;
            String timing = "dtFromThrowMs=" + dtFromThrow
                    + ", dtFromPrevHitMs=" + dtFromPrevHit
                    + ", pairRatio=" + formatDistance(match.pairRatio())
                    + ", backboneRatio=" + formatDistance(match.backboneRatio())
                    + ", timingScore=" + formatDistance(match.score())
                    + ", pingPaddingMs=" + padding;

            resolvedBoneChainEntityIds.add(outgoing.entityId);
            resolvedBoneChainEntityIds.add(returnHit.entityId);
            resolvedBoneChainEntityIds.add(backbone.entityId);
            debugDamageClassification(outgoing, "ignored-bone-out",
                    "resolved backwards after " + trigger + "; " + timing);
            debugDamageClassification(returnHit, "ignored-bone-return",
                    "resolved backwards after " + trigger + "; " + timing);
            consumeBoneDamageEntity(outgoing.entityId, now);
            consumeBoneDamageEntity(returnHit.entityId, now);
            consumeBoneDamageEntity(backbone.entityId, now);

            recordBackboneEntity(
                    backbone,
                    List.of(outgoing.owner),
                    now,
                    "resolved backwards after " + trigger + "; " + timing,
                    "backwards"
            );
            boneSequences.removeIf(sequence -> sequence.targetId == targetId
                    && (sequence.outgoingEntityId == outgoing.entityId
                        || sequence.returnEntityId == returnHit.entityId));
            debug("Backbone chain resolved backwards: outgoing entity=" + outgoing.entityId
                    + ", return entity=" + returnHit.entityId
                    + ", Backbone entity=" + backbone.entityId + ", " + timing + ".");
            resolvedCount++;
        }
        return resolvedCount;
    }

    private static RetroBackboneMatch findRetroBackboneMatch(
            int targetId,
            long now,
            long padding
    ) {
        List<DamageHologramCandidate> events = new ArrayList<>(recentDamageHistory);
        double minimumBackboneRatio = Math.max(2.0, MIN_BONE_DAMAGE_RATIO);
        RetroBackboneMatch best = null;

        for (int backboneIndex = events.size() - 1; backboneIndex >= 0; backboneIndex--) {
            DamageHologramCandidate backbone = events.get(backboneIndex);
            if (!backbone.critStyled
                    || backbone.targetId != targetId
                    || now - backbone.timeMs > DAMAGE_HOLOGRAM_HISTORY_MS
                    || resolvedBackboneEntityIds.contains(backbone.entityId)
                    || resolvedBoneChainEntityIds.contains(backbone.entityId)) {
                continue;
            }

            for (int returnIndex = backboneIndex - 1; returnIndex >= 0; returnIndex--) {
                DamageHologramCandidate returnHit = events.get(returnIndex);
                if (!returnHit.critStyled
                        || returnHit.targetId != targetId
                        || returnHit.timeMs >= backbone.timeMs
                        || resolvedBoneChainEntityIds.contains(returnHit.entityId)) {
                    continue;
                }
                long dtFromPrevHit = backbone.timeMs - returnHit.timeMs;
                double normalFinalScore = timingCorridorScore(
                        dtFromPrevHit,
                        BACKBONE_POST_RETURN_MIN_MS,
                        BACKBONE_POST_RETURN_MAX_MS,
                        padding
                );
                double retroFinalScore = timingCorridorScore(
                        dtFromPrevHit,
                        RETRO_BACKBONE_MIN_GAP_MS,
                        RETRO_BACKBONE_MAX_GAP_MS,
                        padding
                );
                if (retroFinalScore <= 0.0
                        || backbone.damage / returnHit.damage < minimumBackboneRatio) {
                    continue;
                }
                double finalTimingScore = normalFinalScore > 0.0
                        ? normalFinalScore
                        : retroFinalScore * 0.5;

                for (int outgoingIndex = returnIndex - 1; outgoingIndex >= 0; outgoingIndex--) {
                    DamageHologramCandidate outgoing = events.get(outgoingIndex);
                    if (!outgoing.critStyled
                            || outgoing.targetId != targetId
                            || !outgoing.owner.equals(returnHit.owner)
                            || outgoing.timeMs >= returnHit.timeMs
                            || resolvedBoneChainEntityIds.contains(outgoing.entityId)) {
                        continue;
                    }

                    long dtBetweenPair = returnHit.timeMs - outgoing.timeMs;
                    double pairTimingScore = timingCorridorScore(
                            dtBetweenPair,
                            BONE_PAIR_MIN_GAP_MS,
                            BONE_RETURN_WINDOW_MS,
                            padding
                    );
                    double pairRatio = returnHit.damage / outgoing.damage;
                    if (pairTimingScore <= 0.0
                            || pairRatio < BONE_PAIR_MIN_RATIO
                            || pairRatio > BONE_PAIR_MAX_RATIO) {
                        continue;
                    }

                    long throwEpoch = outgoing.boneThrowEpochMs > 0L
                            ? outgoing.boneThrowEpochMs
                            : returnHit.boneThrowEpochMs > 0L
                                ? returnHit.boneThrowEpochMs
                                : backbone.boneThrowEpochMs;
                    double throwTimingScore = pairTimingScore;
                    if (throwEpoch > 0L) {
                        long dtFromThrow = backbone.timeMs - throwEpoch;
                        long returnFromThrow = returnHit.timeMs - throwEpoch;
                        throwTimingScore = timingCorridorScore(
                                dtFromThrow,
                                returnFromThrow + RETRO_BACKBONE_MIN_GAP_MS,
                                returnFromThrow + RETRO_BACKBONE_MAX_GAP_MS,
                                padding
                        );
                    }

                    double ratioScore = 1.0
                            - Math.abs(pairRatio - 2.0) / (BONE_PAIR_MAX_RATIO - 2.0);
                    double backboneDamageScore = Math.min(
                            1.0, backbone.damage / returnHit.damage / minimumBackboneRatio
                    );
                    double score = ratioScore * 0.4
                            + pairTimingScore * 0.2
                            + finalTimingScore * 0.25
                            + throwTimingScore * 0.1
                            + backboneDamageScore * 0.05;
                    if (best == null || score > best.score()) {
                        best = new RetroBackboneMatch(
                                outgoing,
                                returnHit,
                                backbone,
                                pairRatio,
                                backbone.damage / returnHit.damage,
                                score,
                                throwEpoch
                        );
                    }
                }
            }
        }
        return best;
    }

    private static void recordBackboneEntity(
            DamageHologramCandidate event,
            Iterable<String> owners,
            long now,
            String reason,
            String direction
    ) {
        if (!event.critStyled) {
            debugDamageClassification(event, "rejected",
                    "non-crit/gray hologram was blocked from Backbone recording");
            return;
        }
        if (!resolvedBackboneEntityIds.add(event.entityId)) return;
        resolvedBoneChainEntityIds.add(event.entityId);
        List<String> ownerList = new ArrayList<>();
        owners.forEach(ownerList::add);
        String ownerText = ownerList.isEmpty() ? event.owner : String.join(" / ", ownerList);
        if (!SudConfig.devDummyMode && event.boneThrowEpochMs > 0L) {
            recordedKuudraBackboneThrowEpochs.put(event.owner, event.boneThrowEpochMs);
        }
        lastBackboneDamageMs = now;
        lastBackboneDamageValue = event.damage;
        consumeBoneDamageEntity(event.entityId, now);
        debugDamageClassification(event, "bone_excluded",
                direction + " classification; " + reason + "; owners=" + ownerText);
    }

    private static void consumeBoneDamageEntity(int entityId, long now) {
        if (entityId < 0) return;
        consumedBoneDamageEntityIds.add(entityId);
        markHologramConsumed(entityId, now);
        recentDamageHolograms.removeIf(candidate -> candidate.entityId == entityId);
        removePullContribution(entityId);
    }

    private static boolean isDamageEntityConsumed(int entityId, long now, boolean includeSeen) {
        return (includeSeen && isHologramConsumed(entityId, now))
                || consumedBoneDamageEntityIds.contains(entityId)
                || resolvedBackboneEntityIds.contains(entityId)
                || resolvedBoneChainEntityIds.contains(entityId);
    }

    private static void flushDeferredBackboneResolutions() {
        if (deferBackboneResolution || deferredBackboneResolutions.isEmpty()) return;
        List<BackboneResolutionRequest> requests = new ArrayList<>(deferredBackboneResolutions);
        deferredBackboneResolutions.clear();
        for (BackboneResolutionRequest request : requests) {
            resolveRecentBackboneRetroactively(request.targetId(), request.timeMs(), request.trigger());
        }
    }

    private static boolean hasPotentialBackboneCandidate(long now) {
        for (TrackedBone bone : activeBones) {
            long age = now - bone.boneThrowEpochMs;
            if (age < 0L || age > MAX_BONE_FLIGHT_MS) continue;
            if (bone.lastMatchedHitMs >= 0L
                    && now - bone.lastMatchedHitMs <= IMPACT_MATCH_WINDOW_MS) {
                continue;
            }
            if (bone.impactTimeMs > 0L
                    && Math.abs(now - bone.impactTimeMs) <= IMPACT_MATCH_WINDOW_MS) {
                return true;
            }
            double potentialImpactDistanceSq = (SudConfig.devDummyMode ? 4.0 : 25.0) * 4.0;
            if (bone.impactTimeMs < 0L && bone.closestDistSq <= potentialImpactDistanceSq) {
                return true;
            }
        }
        return false;
    }

    private static void recordPull(ClientLevel level, LivingEntity target, double damage, long now, String source) {
        recordPull(level, target, damage, now, source, -1);
    }

    private static void recordPull(
            ClientLevel level,
            LivingEntity target,
            double damage,
            long now,
            String source,
            int entityId
    ) {
        if (!Double.isFinite(damage) || damage <= 0.0) {
            debug("Pull candidate skipped: damage was not a positive finite value.");
            return;
        }
        if (!SudConfig.devDummyMode && damage < SudConfig.minPullDamage) {
            debug("Pull candidate skipped: " + formatCompact(damage)
                    + " is below minimum pull threshold (" + formatCompact(SudConfig.minPullDamage) + ").");
            return;
        }
        resolveRecentBackboneRetroactively(target.getId(), now, "Pull classification");
        if (entityId >= 0 && resolvedBackboneEntityIds.contains(entityId)) {
            return;
        }
        if (entityId >= 0 && consumedBoneDamageEntityIds.contains(entityId)) {
            debug("Pull candidate skipped: hologram entity " + entityId
                    + " was already consumed by Bonemerang/Backbone tracking.");
            return;
        }

        List<String> pullers = selectTightPullCredit(level, target, now);

        if (pendingPull != null && now - pendingPull.lastHitMs > SudConfig.pullGroupingWindowMs) {
            flushPendingPull();
        }
        if (pendingPull == null) {
            pendingPull = new PendingPull();
            debug("Pull group started [" + source + "].");
        }
        pendingPull.contributions.add(new PullHitContribution(
                entityId, damage, List.copyOf(pullers), source, now, lastBackboneDamageValue
        ));
        pendingPull.rebuildFromContributions();
    }

    /**
     * Tightly credits a pull to the single most recent/closest active actor:
     * 1) Players within range who swung/used a Rend pull item within RECENT_PULL_CUE_WINDOW_MS.
     * 2) Fallback: players within range who held a pull item (excluding bonemerang) within RECENT_HELD_WINDOW_MS.
     */
    private static List<String> selectTightPullCredit(ClientLevel level, LivingEntity target, long now) {
        double maxDistSq = SudConfig.devDummyMode ? 196.0 : 225.0;
        String bestCuePlayer = null;
        long bestCueTime = Long.MIN_VALUE;
        double bestCueDistSq = Double.MAX_VALUE;

        String bestHeldPlayer = null;
        long bestHeldTime = Long.MIN_VALUE;
        double bestHeldDistSq = Double.MAX_VALUE;

        for (Player player : level.players()) {
            double distSq = player.distanceToSqr(target);
            if (distSq > maxDistSq) continue;
            String name = player.getName().getString();

            Long cueAt = recentPullCueActors.get(name);
            if (cueAt != null && now >= cueAt && now - cueAt <= RECENT_PULL_CUE_WINDOW_MS) {
                if (cueAt > bestCueTime || (cueAt == bestCueTime && distSq < bestCueDistSq)) {
                    bestCueTime = cueAt;
                    bestCueDistSq = distSq;
                    bestCuePlayer = name;
                }
            }

            Long heldAt = recentPullHolders.get(name);
            if (heldAt != null && now >= heldAt && now - heldAt <= RECENT_HELD_WINDOW_MS) {
                if (heldAt > bestHeldTime || (heldAt == bestHeldTime && distSq < bestHeldDistSq)) {
                    bestHeldTime = heldAt;
                    bestHeldDistSq = distSq;
                    bestHeldPlayer = name;
                }
            }
        }

        if (bestCuePlayer != null) return List.of(bestCuePlayer);
        if (bestHeldPlayer != null) return List.of(bestHeldPlayer);
        return List.of();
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
        if (!passesPullRelativeThreshold(completed)) {
            debug("Pull group rejected: " + formatCompact(completed.damage)
                    + " is below minimum pull threshold (" + formatCompact(SudConfig.minPullDamage) + ").");
            return;
        }

        completedPullGroups.add(completed);
        while (completedPullGroups.size() > 5) {
            completedPullGroups.remove(0);
        }
        refreshPullRows();
        String row = formatPullGroup(completed);
        debug("Pull [" + completed.source + "] -> " + row);
    }

    private static void removePullContribution(int entityId) {
        if (entityId < 0) return;
        if (pendingPull != null && removeContribution(pendingPull, entityId)) {
            if (pendingPull.contributions.isEmpty()) {
                pendingPull = null;
            } else {
                pendingPull.rebuildFromContributions();
            }
        }

        Iterator<PendingPull> groups = completedPullGroups.iterator();
        while (groups.hasNext()) {
            PendingPull group = groups.next();
            if (!removeContribution(group, entityId)) continue;
            if (group.contributions.isEmpty()) {
                groups.remove();
            } else {
                group.rebuildFromContributions();
                if (!passesPullRelativeThreshold(group)) {
                    groups.remove();
                }
            }
        }
        refreshPullRows();
    }

    private static boolean removeContribution(PendingPull group, int entityId) {
        return group.contributions.removeIf(hit -> hit.entityId() == entityId);
    }

    private static boolean passesPullRelativeThreshold(PendingPull group) {
        if (!Double.isFinite(group.damage) || group.damage <= 0.0) return false;
        return SudConfig.devDummyMode || group.damage >= SudConfig.minPullDamage;
    }

    private static void refreshPullRows() {
        pullRows.clear();
        for (PendingPull group : completedPullGroups) {
            pullRows.add(formatPullGroup(group));
        }
    }

    private static String formatPullGroup(PendingPull group) {
        return String.join(" / ", group.pullers) + ": "
                + formatCompact(group.damage) + (group.estimated ? " (est.)" : "")
                + " (" + getElapsedFormattedAt(group.firstHitMs) + ")";
    }

    public static double parseDamageValue(String value) {
        Matcher matcher = DAMAGE_PATTERN.matcher(stripFormatting(value));
        if (!matcher.matches()) return Double.NaN;
        String normalized = matcher.group(1).replace(",", "").replaceAll("\\s+", "").trim()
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

    private static void markRendCue(
            ClientLevel level,
            LivingEntity target,
            long now,
            String source
    ) {
        lastRendCueMs = now;
        lastRendCueTargetId = target.getId();
        lastRendCueUsedMs = 0L;
        debug("Rend pull cue detected for target " + target.getId() + " from " + source + ".");
        resolveRecentBackboneRetroactively(target.getId(), now, "Pull cue: " + source);
        resolvePullFromRecentBuffer(level, target, now, source);
    }

    private static void resolvePullFromRecentBuffer(
            ClientLevel level,
            LivingEntity target,
            long now,
            String cueSource
    ) {
        DamageHologramCandidate match = null;
        Iterator<DamageHologramCandidate> candidates = recentDamageHolograms.descendingIterator();
        while (candidates.hasNext()) {
            DamageHologramCandidate candidate = candidates.next();
            long ageMs = now - candidate.timeMs;
            if (ageMs < 0L || ageMs > REND_PULL_HOLOGRAM_LOOKBACK_MS) continue;
            if (candidate.targetId != target.getId()
                    || candidate.critStyled
                    || isDamageEntityConsumed(candidate.entityId, now, false)) {
                continue;
            }
            match = candidate;
            break;
        }
        if (match == null) {
            debug("Rend pull cue had no unconsumed non-crit damage hologram within "
                    + REND_PULL_HOLOGRAM_LOOKBACK_MS + " ms; crit/overload holograms were not considered.");
            return;
        }

        recentDamageHolograms.remove(match);
        recordPull(level, target, match.damage, now,
                "Rend cue + preceding non-crit damage hologram (" + cueSource + ")",
                match.entityId);
        consumeRendCue(target.getId(), now);
        lastPullHologramMs = now;
        lastPullHologramTargetId = target.getId();
        lastPullHologramDamage = match.damage;
        debugDamageClassification(match, "pull",
                "non-crit hologram matched the subsequent Rend cue within "
                        + REND_PULL_HOLOGRAM_LOOKBACK_MS + " ms");
    }

    private static boolean hasRecentRendCue(int targetId, long now) {
        return targetId == lastRendCueTargetId
                && now - lastRendCueMs >= 0L
                && now - lastRendCueMs <= REND_PULL_CUE_WINDOW_MS
                && (lastRendCueUsedMs == 0L
                || now - lastRendCueUsedMs <= SudConfig.pullGroupingWindowMs);
    }

    private static void consumeRendCue(int targetId, long now) {
        if (targetId == lastRendCueTargetId && lastRendCueUsedMs == 0L) {
            lastRendCueUsedMs = now;
        }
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

    private static void debugDamageClassification(
            int entityId,
            String rawText,
            String plainText,
            double damage,
            String classification,
            String reason
    ) {
        long dtFromThrowMs = -1L;
        long dtFromPrevHitMs = -1L;
        DamageStyle damageStyle = classifyDamageStyle(rawText);
        if (currentDamageTrace != null && currentDamageTrace.entityId == entityId) {
            dtFromThrowMs = currentDamageTrace.dtFromThrowMs();
            dtFromPrevHitMs = currentDamageTrace.dtFromPrevHitMs;
            damageStyle = new DamageStyle(
                    currentDamageTrace.style,
                    currentDamageTrace.rawStyle,
                    currentDamageTrace.critStyled
            );
        }
        debugDamageClassificationWithStyle(
                entityId, rawText, plainText, damage, classification, reason,
                dtFromThrowMs, dtFromPrevHitMs, damageStyle
        );
    }

    private static void debugDamageClassification(
            DamageHologramCandidate event,
            String classification,
            String reason
    ) {
        debugDamageClassificationWithStyle(
                event.entityId,
                event.rawText,
                event.plainText,
                event.damage,
                classification,
                reason,
                event.dtFromThrowMs(),
                event.dtFromPrevHitMs,
                new DamageStyle(event.style, event.rawStyle, event.critStyled)
        );
    }

    private static void debugDamageClassification(
            int entityId,
            String rawText,
            String plainText,
            double damage,
            String classification,
            String reason,
            long dtFromThrowMs,
            long dtFromPrevHitMs
    ) {
        debugDamageClassificationWithStyle(
                entityId, rawText, plainText, damage, classification, reason,
                dtFromThrowMs, dtFromPrevHitMs, classifyDamageStyle(rawText)
        );
    }

    private static void debugDamageClassificationWithStyle(
            int entityId,
            String rawText,
            String plainText,
            double damage,
            String classification,
            String reason,
            long dtFromThrowMs,
            long dtFromPrevHitMs,
            DamageStyle damageStyle
    ) {
        String damageText = Double.isFinite(damage) ? Double.toString(damage) : "unparsed";
        debug("Damage hologram entity=" + entityId
                + " damage=" + damageText
                + " dtFromThrowMs=" + dtFromThrowMs
                + " dtFromPrevHitMs=" + dtFromPrevHitMs
                + " mode=" + (SudConfig.devDummyMode ? "dummy" : "live")
                + " style=" + damageStyle.style()
                + " rawStyle=\"" + escapeDebugText(damageStyle.rawStyle()) + "\""
                + " classification=" + classification
                + " reason=\"" + escapeDebugText(reason) + "\""
                + " raw=\"" + escapeDebugText(rawText) + "\""
                + " stripped=\"" + escapeDebugText(plainText) + "\".");
    }

    private static void debugDamageRejectionOnce(
            int entityId,
            String rawText,
            String plainText,
            double damage,
            String reason
    ) {
        if (SudConfig.debugChat && debuggedCandidateIds.add(entityId)) {
            debugDamageClassification(entityId, rawText, plainText, damage, "rejected", reason);
        }
    }

    private static void debugDamageRejectionOnce(
            DamageHologramCandidate event,
            String reason
    ) {
        if (SudConfig.debugChat && debuggedCandidateIds.add(event.entityId)) {
            debugDamageClassification(event, "rejected", reason);
        }
    }

    private static boolean isHologramConsumed(int entityId, long now) {
        Long consumedAt = consumedHologramTimes.get(entityId);
        if (consumedAt != null && now - consumedAt <= CONSUMED_HOLOGRAM_DEDUP_WINDOW_MS) {
            return true;
        }
        return seenEntityIds.contains(entityId);
    }

    private static void markHologramConsumed(int entityId, long now) {
        seenEntityIds.add(entityId);
        consumedHologramTimes.put(entityId, now);
    }

    private static void pruneCombatState(ClientLevel level, long now) {
        consumedHologramTimes.entrySet().removeIf(entry ->
                now - entry.getValue() > CONSUMED_HOLOGRAM_DEDUP_WINDOW_MS);
        recentDamageHolograms.removeIf(candidate ->
                now - candidate.timeMs > DAMAGE_HOLOGRAM_HISTORY_MS);
        Iterator<DamageHologramCandidate> history = recentDamageHistory.iterator();
        while (history.hasNext()) {
            DamageHologramCandidate candidate = history.next();
            if (now - candidate.timeMs <= DAMAGE_HOLOGRAM_HISTORY_MS) continue;
            history.remove();
            damageHistoryByEntityId.remove(candidate.entityId, candidate);
            consumedBoneDamageEntityIds.remove(candidate.entityId);
            resolvedBackboneEntityIds.remove(candidate.entityId);
            resolvedBoneChainEntityIds.remove(candidate.entityId);
        }
        latestDamageHologramTimes.entrySet().removeIf(entry ->
                now - entry.getValue() > DAMAGE_HOLOGRAM_HISTORY_MS);
        recentBoneThrowEpochs.entrySet().removeIf(entry ->
                now - entry.getValue() > DAMAGE_HOLOGRAM_HISTORY_MS);
        recordedKuudraBackboneThrowEpochs.entrySet().removeIf(entry ->
                now - entry.getValue() > DAMAGE_HOLOGRAM_HISTORY_MS * 4L);
        recentIceSprayHolders.entrySet().removeIf(entry -> now - entry.getValue() > 3_000L);
        recentPullHolders.entrySet().removeIf(entry -> now - entry.getValue() > 3_000L);
        recentPullCueActors.entrySet().removeIf(entry -> now - entry.getValue() > 3_000L);
        if (previousHeldItemNames.size() > 64 || previousSwingState.size() > 64 || previousBoneUseState.size() > 64) {
            Set<String> present = new HashSet<>();
            for (Player player : level.players()) {
                present.add(player.getName().getString());
            }
            previousHeldItemNames.keySet().retainAll(present);
            previousSwingState.keySet().retainAll(present);
            previousBoneUseState.keySet().retainAll(present);
        }
        if (consumedBoneDamageEntityIds.size() > 2048) consumedBoneDamageEntityIds.clear();
        if (resolvedBackboneEntityIds.size() > 2048) resolvedBackboneEntityIds.clear();
        if (resolvedBoneChainEntityIds.size() > 2048) resolvedBoneChainEntityIds.clear();
        boneSequences.removeIf(sequence -> {
            long eventTime = sequence.returnAtMs >= 0L ? sequence.returnAtMs : sequence.outgoingAtMs;
            long maxAge = sequence.returnAtMs >= 0L
                    ? BACKBONE_POST_RETURN_MAX_MS + MAX_PING_PADDING_MS + TICK_JITTER_PADDING_MS
                    : BONE_RETURN_WINDOW_MS + MAX_PING_PADDING_MS + TICK_JITTER_PADDING_MS;
            return now - eventTime > maxAge;
        });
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

    private static DamageStyle classifyDamageStyle(String rawText) {
        String raw = rawText == null ? "" : rawText;
        Matcher styleMatcher = FORMAT_STYLE_PATTERN.matcher(raw);
        List<String> colorCodes = new ArrayList<>();
        boolean gray = false;
        boolean coloredCrit = false;
        while (styleMatcher.find()) {
            String code = styleMatcher.group(1).toLowerCase(Locale.ROOT);
            colorCodes.add("§" + code);
            gray |= code.equals("7") || code.equals("8");
            coloredCrit |= code.equals("6") || code.equals("e")
                    || code.equals("c") || code.equals("d");
        }

        String plain = stripFormatting(raw);
        String upperPlain = plain.toUpperCase(Locale.ROOT);
        LinkedHashSet<String> markers = new LinkedHashSet<>();
        for (int i = 0; i < plain.length(); i++) {
            char marker = plain.charAt(i);
            if ("✧✦✯✪✵✷★☆❤⚡".indexOf(marker) >= 0) {
                markers.add(String.valueOf(marker));
            }
        }
        boolean overloadMarker = upperPlain.contains("OVERLOAD")
                || markers.contains("✯")
                || markers.contains("✪")
                || markers.contains("✵")
                || markers.contains("✷");
        boolean critMarker = markers.stream().anyMatch(marker ->
                "✧✦★☆❤⚡".contains(marker));

        String style;
        boolean critStyled;
        if (gray) {
            style = "non-crit";
            critStyled = false;
        } else if (overloadMarker) {
            style = "overload";
            critStyled = true;
        } else if (critMarker || coloredCrit) {
            style = "crit";
            critStyled = true;
        } else {
            style = "non-crit";
            critStyled = false;
        }

        String rawStyle = "codes=" + (colorCodes.isEmpty() ? "none" : String.join(",", colorCodes))
                + ";markers=" + (markers.isEmpty() ? "none" : String.join("", markers));
        return new DamageStyle(style, rawStyle, critStyled);
    }

    private static DamageStyle classifyDamageStyle(Component component, String rawText) {
        DamageStyle textStyle = classifyDamageStyle(rawText);
        LinkedHashSet<Integer> componentColors = new LinkedHashSet<>();
        collectComponentColors(component, componentColors);
        boolean componentGray = componentColors.stream().anyMatch(RendTracker::isGrayTextColor);
        boolean componentCritColor = componentColors.stream().anyMatch(color ->
                color != 0xFFFFFF && color != 0x000000 && !isGrayTextColor(color));
        boolean rawGray = textStyle.rawStyle().contains("§7")
                || textStyle.rawStyle().contains("§8");

        String style = textStyle.style();
        boolean critStyled = textStyle.critStyled();
        if (rawGray || componentGray) {
            style = "non-crit";
            critStyled = false;
        } else if (!critStyled && componentCritColor) {
            style = "crit";
            critStyled = true;
        }

        String componentStyle = componentColors.isEmpty()
                ? "none"
                : componentColors.stream()
                    .map(color -> String.format(Locale.ROOT, "#%06X", color))
                    .reduce((left, right) -> left + "," + right)
                    .orElse("none");
        return new DamageStyle(style, textStyle.rawStyle() + ";componentColors=" + componentStyle,
                critStyled);
    }

    private static void collectComponentColors(Component component, Set<Integer> colors) {
        if (component == null) return;
        var color = component.getStyle().getColor();
        if (color != null) {
            colors.add(color.getValue());
        }
        for (Component sibling : component.getSiblings()) {
            collectComponentColors(sibling, colors);
        }
    }

    private static boolean isGrayTextColor(int color) {
        int red = (color >> 16) & 0xFF;
        int green = (color >> 8) & 0xFF;
        int blue = color & 0xFF;
        return Math.max(red, Math.max(green, blue)) - Math.min(red, Math.min(green, blue)) <= 6
                && red >= 32
                && red <= 224;
    }

    public static String formatCompact(double value) {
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
