package com.sudaddons.kuudra;

import com.sudaddons.config.SudConfig;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.cubemob.MagmaCube;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tracks Last Breath bow shots hit on Kuudra (or the nearest target in Dev Dummy Mode),
 * including shots fired by party members, and renders a compact HUD counter.
 */
public final class LastBreathTracker {
    public static int lastBoxWidth = 108;
    public static int lastBoxHeight = 36;
    private static int unscaledBoxWidth = 108;
    private static int unscaledBoxHeight = 36;
    private static double renderedScale = 1.0;

    private static final long SHOT_ARROW_MATCH_WINDOW_MS = 450L;
    private static final long ARROW_HIT_MAX_LIFETIME_MS = 2500L;
    private static final long CREDITED_ARROW_EXPIRE_MS = 10_000L;
    private static final long LB_HOLD_EXPIRE_MS = 5_000L;
    private static final long HIT_COOLDOWN_EXPIRE_MS = 2_000L;
    private static final long PER_PLAYER_HIT_COOLDOWN_MS = 200L;
    private static final double TARGET_HIT_EXPAND = 1.5;

    private static final Map<String, Boolean> WAS_DRAWING_LB = new HashMap<>();
    private static final Map<String, Long> LAST_LB_HOLD_MS = new HashMap<>();
    private static final Map<String, Long> LAST_HIT_CREDIT_MS = new HashMap<>();
    private static final List<PendingShot> PENDING_SHOTS = new ArrayList<>();
    private static final Map<Integer, TrackedArrow> TRACKED_ARROWS = new HashMap<>();
    private static final Map<Integer, Long> CREDITED_ARROW_TIMES = new HashMap<>();
    private static final Map<String, Integer> HITS_BY_PLAYER = new LinkedHashMap<>();
    private static int totalHits = 0;
    private static int lastTargetId = -1;
    private static int lastTargetArrowCount = 0;
    private static WeakReference<ClientLevel> lastLevel = new WeakReference<>(null);

    private LastBreathTracker() {}

    public static int totalHits() {
        return totalHits;
    }

    public static void reset() {
        WAS_DRAWING_LB.clear();
        LAST_LB_HOLD_MS.clear();
        LAST_HIT_CREDIT_MS.clear();
        PENDING_SHOTS.clear();
        TRACKED_ARROWS.clear();
        CREDITED_ARROW_TIMES.clear();
        HITS_BY_PLAYER.clear();
        totalHits = 0;
        lastTargetId = -1;
        lastTargetArrowCount = 0;
    }

    public static void tick(Minecraft client) {
        if (!SudConfig.lastBreathTrackerEnabled || client == null || client.level == null || client.player == null) {
            if (lastLevel.get() != null || !WAS_DRAWING_LB.isEmpty() || !TRACKED_ARROWS.isEmpty()) {
                lastLevel = new WeakReference<>(null);
                reset();
            }
            return;
        }
        if (client.level != lastLevel.get()) {
            lastLevel = new WeakReference<>(client.level);
            reset();
        }

        KuudraPhaseTracker.Phase phase = KuudraPhaseTracker.phase();
        if (!SudConfig.devDummyMode && (phase == KuudraPhaseTracker.Phase.IDLE || phase == KuudraPhaseTracker.Phase.END)) {
            WAS_DRAWING_LB.clear();
            LAST_LB_HOLD_MS.clear();
            LAST_HIT_CREDIT_MS.clear();
            PENDING_SHOTS.clear();
            TRACKED_ARROWS.clear();
            CREDITED_ARROW_TIMES.clear();
            return;
        }

        ClientLevel level = client.level;
        long now = System.currentTimeMillis();
        LivingEntity target = findTarget(level, client.player);

        // Prune expired tracking entries so long sessions never accumulate stale keys.
        LAST_LB_HOLD_MS.entrySet().removeIf(e -> now - e.getValue() > LB_HOLD_EXPIRE_MS);
        LAST_HIT_CREDIT_MS.entrySet().removeIf(e -> now - e.getValue() > HIT_COOLDOWN_EXPIRE_MS);
        CREDITED_ARROW_TIMES.entrySet().removeIf(e -> now - e.getValue() > CREDITED_ARROW_EXPIRE_MS);
        if (WAS_DRAWING_LB.size() > 64) {
            Set<String> present = new HashSet<>();
            for (Player player : level.players()) {
                present.add(player.getName().getString());
            }
            WAS_DRAWING_LB.keySet().retainAll(present);
        }

        // 1) Detect Last Breath bow releases by all players (self + party members).
        for (Player player : level.players()) {
            String name = player.getName().getString();
            ItemStack mainHand = player.getMainHandItem();
            ItemStack useItem = player.getUseItem();
            boolean holdingLb = isLastBreath(mainHand);
            boolean drawingLb = player.isUsingItem() && (isLastBreath(useItem) || holdingLb);
            if (holdingLb || drawingLb) {
                LAST_LB_HOLD_MS.put(name, now);
            }
            boolean wasDrawing = WAS_DRAWING_LB.getOrDefault(name, false);
            WAS_DRAWING_LB.put(name, drawingLb);

            if (wasDrawing && !drawingLb) {
                PENDING_SHOTS.add(new PendingShot(name, player.getEyePosition(), now));
            }
        }

        // Prune expired pending shots.
        PENDING_SHOTS.removeIf(shot -> now - shot.timeMs() > SHOT_ARROW_MATCH_WINDOW_MS);

        // 2) Match newly spawned arrows to players who released/held a Last Breath.
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof AbstractArrow arrow)) continue;
            int id = arrow.getId();
            if (CREDITED_ARROW_TIMES.containsKey(id) || TRACKED_ARROWS.containsKey(id)) continue;

            String ownerName = resolveArrowOwner(level, arrow, now);
            if (ownerName != null) {
                TRACKED_ARROWS.put(id, new TrackedArrow(id, ownerName, arrow.position(), now));
            }
        }

        // 3) Check tracked LB arrows for hits on the target.
        if (target != null) {
            AABB hitBox = target.getBoundingBox().inflate(TARGET_HIT_EXPAND);
            Set<Integer> seenIds = new HashSet<>();
            for (Entity entity : level.entitiesForRendering()) {
                if (!(entity instanceof AbstractArrow arrow)) continue;
                int id = arrow.getId();
                TrackedArrow tracked = TRACKED_ARROWS.get(id);
                if (tracked == null) continue;
                seenIds.add(id);

                Vec3 pos = arrow.position();
                if (hitBox.contains(pos) || hitBox.clip(tracked.lastPos, pos).isPresent()) {
                    creditHit(tracked.owner, id, now);
                    TRACKED_ARROWS.remove(id);
                } else {
                    tracked.lastPos = pos;
                }
            }

            // Arrows that vanished while very close to the target hitbox count as hits.
            Iterator<Map.Entry<Integer, TrackedArrow>> iter = TRACKED_ARROWS.entrySet().iterator();
            while (iter.hasNext()) {
                TrackedArrow tracked = iter.next().getValue();
                if (seenIds.contains(tracked.entityId)) {
                    if (now - tracked.spawnMs > ARROW_HIT_MAX_LIFETIME_MS) {
                        iter.remove();
                    }
                    continue;
                }
                if (hitBox.inflate(1.0).contains(tracked.lastPos)) {
                    creditHit(tracked.owner, tracked.entityId, now);
                }
                iter.remove();
            }

            // Fallback: arrow count increment on target within match window of an LB release.
            int arrowCount = target.getArrowCount();
            if (target.getId() == lastTargetId && arrowCount > lastTargetArrowCount && !PENDING_SHOTS.isEmpty()) {
                int delta = Math.min(arrowCount - lastTargetArrowCount, PENDING_SHOTS.size());
                for (int i = 0; i < delta; i++) {
                    PendingShot shot = PENDING_SHOTS.removeFirst();
                    creditHit(shot.owner(), -1, now);
                }
            }
            lastTargetId = target.getId();
            lastTargetArrowCount = arrowCount;
        } else {
            TRACKED_ARROWS.entrySet().removeIf(e -> now - e.getValue().spawnMs > ARROW_HIT_MAX_LIFETIME_MS);
            lastTargetId = -1;
            lastTargetArrowCount = 0;
        }
    }

    public static void renderHud(GuiGraphicsExtractor graphics, DeltaTracker delta) {
        if (!SudConfig.lastBreathTrackerEnabled) return;
        KuudraPhaseTracker.Phase phase = KuudraPhaseTracker.phase();
        if (SudConfig.lbHideAfterBuild && !SudConfig.devDummyMode && isAfterBuildPhase(phase)) {
            return;
        }
        boolean activePhase = SudConfig.devDummyMode
                || (phase != KuudraPhaseTracker.Phase.IDLE && phase != KuudraPhaseTracker.Phase.END);
        if (!activePhase && totalHits == 0) return;
        renderOverlay(graphics, false, false);
    }

    private static boolean isAfterBuildPhase(KuudraPhaseTracker.Phase phase) {
        return phase == KuudraPhaseTracker.Phase.EATEN
                || phase == KuudraPhaseTracker.Phase.STUN
                || phase == KuudraPhaseTracker.Phase.KILL
                || phase == KuudraPhaseTracker.Phase.END;
    }

    public static void renderOverlay(GuiGraphicsExtractor graphics, boolean previewMode, boolean selected) {
        if (!SudConfig.lastBreathTrackerEnabled && !previewMode) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        Font font = mc.font;

        int displayTotal = previewMode && totalHits == 0 ? 3 : totalHits;
        String header = "§6§lLAST BREATH §8(" + displayTotal + ")";
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(HITS_BY_PLAYER.entrySet());
        entries.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed());

        List<String> lines = new ArrayList<>();
        if (entries.isEmpty()) {
            if (previewMode) {
                lines.add("§fPlayerA§7: §b2");
                lines.add("§fPlayerB§7: §b1");
            } else {
                lines.add("§8No hits yet");
            }
        } else {
            int limit = Math.min(6, entries.size());
            for (int i = 0; i < limit; i++) {
                Map.Entry<String, Integer> entry = entries.get(i);
                lines.add("§f" + entry.getKey() + "§7: §b" + entry.getValue());
            }
        }

        int maxWidth = font.width(header);
        for (String line : lines) {
            maxWidth = Math.max(maxWidth, font.width(line));
        }
        int boxW = Math.max(108, maxWidth + 16);
        int boxH = 22 + lines.size() * 10 + 4;

        unscaledBoxWidth = boxW;
        unscaledBoxHeight = boxH;
        int screenW = mc.getWindow().getGuiScaledWidth();
        int screenH = mc.getWindow().getGuiScaledHeight();
        updateScaledBounds(screenW, screenH);
        clampPosition(screenW, screenH);

        int x = SudConfig.lbHudX;
        int y = SudConfig.lbHudY;
        graphics.pose().pushMatrix();
        try {
            graphics.pose().translate(x, y);
            graphics.pose().scale((float) renderedScale, (float) renderedScale);

            if (selected) {
                graphics.fill(-1, -1, boxW + 1, 0, 0x668FCBFF);
                graphics.fill(-1, boxH, boxW + 1, boxH + 1, 0x668FCBFF);
                graphics.fill(-1, 0, 0, boxH, 0x668FCBFF);
                graphics.fill(boxW, 0, boxW + 1, boxH, 0x668FCBFF);
            }

            graphics.fill(0, 0, boxW, boxH, 0xAA151D2A);
            graphics.fill(0, 0, 3, boxH, 0xFF38BDF8);
            graphics.text(font, header, 9, 6, 0xFFFFFFFF, true);
            graphics.fill(9, 17, boxW - 7, 18, 0x553B4758);

            int drawY = 21;
            for (String line : lines) {
                graphics.text(font, line, 9, drawY, 0xFFFFFFFF, true);
                drawY += 10;
            }
        } finally {
            graphics.pose().popMatrix();
        }
    }

    public static void updateScaledBounds(int screenWidth, int screenHeight) {
        double fitScale = Math.min(
                screenWidth / (double) unscaledBoxWidth,
                screenHeight / (double) unscaledBoxHeight
        );
        renderedScale = Math.min(SudConfig.lbHudScale, Math.max(0.01, fitScale));
        lastBoxWidth = (int) Math.ceil(unscaledBoxWidth * renderedScale);
        lastBoxHeight = (int) Math.ceil(unscaledBoxHeight * renderedScale);
    }

    public static double getRenderedScale() {
        return renderedScale;
    }

    public static void clampPosition(int screenWidth, int screenHeight) {
        int maxX = Math.max(0, screenWidth - lastBoxWidth);
        int maxY = Math.max(0, screenHeight - lastBoxHeight);
        SudConfig.lbHudX = Math.max(0, Math.min(maxX, SudConfig.lbHudX));
        SudConfig.lbHudY = Math.max(0, Math.min(maxY, SudConfig.lbHudY));
    }

    private static String resolveArrowOwner(ClientLevel level, AbstractArrow arrow, long now) {
        Entity owner = arrow.getOwner();
        if (owner instanceof Player player) {
            String name = player.getName().getString();
            Long lastHeld = LAST_LB_HOLD_MS.get(name);
            if (lastHeld != null && now - lastHeld <= SHOT_ARROW_MATCH_WINDOW_MS) {
                return name;
            }
        }

        Vec3 arrowPos = arrow.position();
        PendingShot best = null;
        double bestDistSq = 12.25; // 3.5 blocks from shooter eye
        for (PendingShot shot : PENDING_SHOTS) {
            double distSq = arrowPos.distanceToSqr(shot.eyePos());
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = shot;
            }
        }
        if (best != null) {
            PENDING_SHOTS.remove(best);
            return best.owner();
        }
        return null;
    }

    private static void creditHit(String playerName, int arrowEntityId, long now) {
        if (playerName == null || playerName.isBlank()) return;
        if (arrowEntityId >= 0 && CREDITED_ARROW_TIMES.putIfAbsent(arrowEntityId, now) != null) return;
        Long prev = LAST_HIT_CREDIT_MS.get(playerName);
        if (prev != null && now - prev < PER_PLAYER_HIT_COOLDOWN_MS) return;
        LAST_HIT_CREDIT_MS.put(playerName, now);
        HITS_BY_PLAYER.merge(playerName, 1, Integer::sum);
        totalHits++;
    }

    private static boolean isLastBreath(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        String name = KuudraPhaseTracker.stripFormatting(stack.getHoverName().getString())
                .toLowerCase(Locale.ROOT);
        return name.contains("last breath");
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
        ArmorStand label = null;
        double bestLabelDist = 900.0;
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof ArmorStand stand && stand.hasCustomName() && stand.getCustomName() != null) {
                String name = KuudraPhaseTracker.stripFormatting(stand.getCustomName().getString())
                        .toLowerCase(Locale.ROOT);
                if (name.contains("dummy")) {
                    double d = stand.distanceToSqr(localPlayer);
                    if (d < bestLabelDist) {
                        bestLabelDist = d;
                        label = stand;
                    }
                }
            }
        }
        LivingEntity best = null;
        double bestDist = label != null ? 16.0 : 625.0;
        Entity anchor = label != null ? label : localPlayer;
        for (Entity entity : level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living)) continue;
            if (living instanceof ArmorStand || living instanceof Player) continue;
            double d = living.distanceToSqr(anchor);
            if (d < bestDist) {
                bestDist = d;
                best = living;
            }
        }
        return best;
    }

    private record PendingShot(String owner, Vec3 eyePos, long timeMs) {}

    private static final class TrackedArrow {
        final int entityId;
        final String owner;
        Vec3 lastPos;
        final long spawnMs;

        TrackedArrow(int entityId, String owner, Vec3 initialPos, long spawnMs) {
            this.entityId = entityId;
            this.owner = owner;
            this.lastPos = initialPos;
            this.spawnMs = spawnMs;
        }
    }
}
