package com.sudaddons.stats;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sudaddons.config.SudConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.world.entity.player.Player;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DungeonStatsChecker {
    private static final Logger LOGGER = LoggerFactory.getLogger(DungeonStatsChecker.class);
    private static final String USER_AGENT = "SudAddons/1.0.31 (Minecraft Fabric client)";
    private static final Pattern PLAYER_NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern PARTY_FINDER_JOIN = Pattern.compile(
            "^Party Finder > ([A-Za-z0-9_]{1,16}) joined the dungeon group! \\(([^)]*)\\)$");
    private static final Pattern PARTY_JOIN = Pattern.compile(
            "^\\[[^\\]]+]\\s+([A-Za-z0-9_]{1,16}) joined the party\\.$");
    private static final Pattern PARTY_STATS_REQUEST = Pattern.compile(
            "^Party > (?:\\[[^\\]]+]\\s*)?([A-Za-z0-9_]{1,16}):\\s*,ds(?:\\s+([A-Za-z0-9_]{1,16}))?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PARTY_POWER_REQUEST = Pattern.compile(
            "^Party > (?:\\[[^\\]]+]\\s*)?([A-Za-z0-9_]{1,16}):\\s*,power(?:\\s+([A-Za-z0-9_]{1,16}))?$",
            Pattern.CASE_INSENSITIVE);
    private static final double[] CATACOMBS_XP = {
            0, 50, 125, 235, 395, 625, 955, 1425, 2095, 3045, 4385,
            6275, 8940, 12700, 17960, 25340, 35640, 50040, 70040, 97640, 135640,
            188140, 259640, 356640, 488640, 668640, 911640, 1239640, 1685640, 2285640, 3079640,
            4139640, 5559640, 7459640, 9959640, 13259640, 17559640, 23159640, 30359640, 39559640, 50559640,
            63559640, 78259640, 95259640, 115559640, 141559640, 179559640, 236559640, 315559640, 424559640,
            574559640
    };
    private static final String[] SKYBLOCK_LEVEL_COLORS = {
            "&7", "&f", "&e", "&a", "&2", "&b", "&3", "&1", "&d", "&5", "&6", "&c", "&4"
    };
    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(3, task -> {
        Thread thread = new Thread(task, "SudAddons-Stats");
        thread.setDaemon(true);
        return thread;
    });
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private DungeonStatsChecker() {}

    public static void fetchStats(String playerName, boolean displayLocally, boolean sendToParty) {
        if (!isPlayerName(playerName)) {
            reportError("Invalid Minecraft player name.");
            return;
        }
        String configuredApiKey = SudConfig.hypixelApiKey == null ? "" : SudConfig.hypixelApiKey.trim();
        EXECUTOR.execute(() -> {
            try {
                StatsResult result = loadStats(playerName, configuredApiKey);
                Minecraft minecraft = Minecraft.getInstance();
                if (minecraft == null) return;
                minecraft.execute(() -> {
                    if (minecraft.player == null) return;
                    if (displayLocally) displayStats(minecraft.player, result);
                    if (sendToParty) sendPartyMessage(minecraft.player, copyableStats(result));
                    if (result.error() != null) reportError(result.error());
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                reportError("Stat lookup was interrupted.");
            } catch (IOException | RuntimeException e) {
                debug("Stat lookup failed for " + playerName + ": " + e.getMessage());
                reportError("Could not fetch stats for " + playerName + ": " + messageOf(e));
            }
        });
    }

    public static void fetchPowerTest(String playerName, boolean sendToParty) {
        if (!isPlayerName(playerName)) {
            reportError("Invalid Minecraft player name.");
            return;
        }
        String configuredApiKey = SudConfig.hypixelApiKey == null ? "" : SudConfig.hypixelApiKey.trim();
        EXECUTOR.execute(() -> {
            try {
                ResolvedPlayer resolved = resolvePlayer(playerName);
                HypixelData hypixel = null;
                String error = null;
                if (!configuredApiKey.isEmpty()) {
                    try {
                        hypixel = fetchHypixel(resolved.uuid(), configuredApiKey);
                        if (hypixel == null) error = "No selected SkyBlock profile is available.";
                    } catch (IOException e) {
                        error = "Hypixel power data unavailable: " + messageOf(e);
                    }
                } else {
                    error = "Hypixel API key is blank; power fields are unavailable.";
                }

                String powerMessage = powerTestMessage(
                        resolved.name(),
                        hypixel == null ? null : hypixel.magicalPower(),
                        hypixel == null ? null : hypixel.selectedPower(),
                        hypixel == null ? null : hypixel.tunings()
                );
                String powerError = error;
                Minecraft minecraft = Minecraft.getInstance();
                if (minecraft == null) return;
                minecraft.execute(() -> {
                    if (minecraft.player == null) return;
                    if (sendToParty) sendPartyMessage(minecraft.player, powerMessage);
                    else minecraft.player.sendSystemMessage(Component.literal(powerMessage));
                    if (powerError != null) reportError(powerError);
                });
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                reportError("Power lookup was interrupted.");
            } catch (IOException | RuntimeException e) {
                debug("Power lookup failed for " + playerName + ": " + e.getMessage());
                reportError("Could not fetch power data for " + playerName + ": " + messageOf(e));
            }
        });
    }

    public static void onIncomingGameChat(Component message) {
        if (message == null) return;
        String text = stripFormatting(message.getString()).trim();
        Matcher match = PARTY_FINDER_JOIN.matcher(text);
        if (match.matches()) {
            handlePartyJoin(match.group(1));
            return;
        }

        match = PARTY_JOIN.matcher(text);
        if (match.matches()) {
            handlePartyJoin(match.group(1));
            return;
        }

        match = PARTY_STATS_REQUEST.matcher(text);
        if (match.matches()) {
            fetchStats(orSender(match.group(2), match.group(1)), false, true);
            return;
        }

        match = PARTY_POWER_REQUEST.matcher(text);
        if (match.matches()) {
            fetchPowerTest(orSender(match.group(2), match.group(1)), true);
        }
    }

    private static void handlePartyJoin(String joiningPlayer) {
        if (!SudConfig.statsOnPartyJoin || isLocalPlayer(joiningPlayer)) return;
        fetchStats(joiningPlayer, true, SudConfig.sendStatsToParty);
    }

    private static StatsResult loadStats(String playerName, String apiKey)
            throws IOException, InterruptedException {
        ResolvedPlayer player = resolvePlayer(playerName);
        Floor floor = selectedFloor();
        JsonObject sbd = null;
        String sbdFailure = null;
        try {
            String endpoint = "https://sbd.evankhell.workers.dev/player/" + player.uuid();
            sbd = parseObject(httpGet(endpoint, null, "SBD"));
        } catch (IOException e) {
            sbdFailure = messageOf(e);
            debug("SBD data unavailable for " + player.name() + ": " + sbdFailure);
        }

        HypixelData hypixel = null;
        String hypixelFailure = null;
        if (!apiKey.isEmpty()) {
            try {
                hypixel = fetchHypixel(player.uuid(), apiKey);
                if (hypixel == null) hypixelFailure = "No selected SkyBlock profile is available.";
            } catch (IOException e) {
                hypixelFailure = messageOf(e);
                debug("Hypixel fallback unavailable for " + player.name() + ": " + hypixelFailure);
            }
        }

        JsonObject sbdDungeons = objectAt(sbd, "dungeons");
        Double cataXp = numberAt(sbdDungeons, "cataxp");
        Long secrets = longAt(sbdDungeons, "secrets");
        Long runs = longAt(sbdDungeons, "runs");
        String pb = readSbdPb(sbdDungeons, floor);
        if (hypixel != null) {
            if (cataXp == null) cataXp = hypixel.cataXp();
            if (secrets == null) secrets = hypixel.secrets();
            if (runs == null) runs = hypixel.runs();
            if (pb == null) pb = hypixel.pb();
        }

        boolean dataAvailable = sbd != null || hypixel != null;
        if (!dataAvailable) {
            String detail = sbdFailure == null ? "SBD data was unavailable." : "SBD: " + sbdFailure + ".";
            if (apiKey.isEmpty()) {
                detail += " Configure a Hypixel API key for fallback data.";
            } else if (hypixelFailure != null) {
                detail += " Hypixel: " + hypixelFailure + ".";
            }
            throw new IOException(detail);
        }

        String error = hypixelFailure == null ? null : "Hypixel fallback unavailable: " + hypixelFailure;
        return new StatsResult(
                player.name(),
                hypixel == null ? null : hypixel.skyblockLevel(),
                cataXp == null ? null : catacombsLevel(cataXp),
                pb == null ? "N/A" : pb,
                floor.name(),
                secrets,
                runs,
                hypixel == null ? null : hypixel.magicalPower(),
                error
        );
    }

    private static ResolvedPlayer resolvePlayer(String requestedName)
            throws IOException, InterruptedException {
        String safeName = requestedName.trim();
        String endpointName = java.net.URLEncoder.encode(safeName, java.nio.charset.StandardCharsets.UTF_8);
        IOException mojangFailure;
        try {
            JsonObject profile = parseObject(httpGet(
                    "https://api.mojang.com/users/profiles/minecraft/" + endpointName, null, "Mojang"
            ));
            UUID uuid = normalizeUuid(stringAt(profile, "id"));
            return new ResolvedPlayer(uuid, stringAt(profile, "name", safeName));
        } catch (IOException e) {
            mojangFailure = e;
            debug("Mojang profile lookup failed for " + safeName + ": " + messageOf(e));
        }

        try {
            JsonObject profile = parseObject(httpGet(
                    "https://api.ashcon.app/mojang/v2/user/" + endpointName, null, "Ashcon"
            ));
            UUID uuid = normalizeUuid(stringAt(profile, "uuid"));
            return new ResolvedPlayer(uuid, stringAt(profile, "username", safeName));
        } catch (IOException e) {
            throw new IOException("Mojang and Ashcon profile lookups failed ("
                    + messageOf(mojangFailure) + "; " + messageOf(e) + ").", e);
        }
    }

    private static HypixelData fetchHypixel(UUID uuid, String apiKey)
            throws IOException, InterruptedException {
        String endpoint = "https://api.hypixel.net/v2/skyblock/profiles?uuid="
                + uuid.toString().replace("-", "");
        JsonObject response = parseObject(httpGet(endpoint, apiKey, "Hypixel"));
        if (!booleanAt(response, "success", true)) {
            throw new IOException(stringAt(response, "cause", stringAt(response, "message", "Hypixel API error.")));
        }
        JsonArray profiles = arrayAt(response, "profiles");
        JsonObject selectedProfile = null;
        if (profiles != null) {
            for (JsonElement profileElement : profiles) {
                if (!profileElement.isJsonObject()) continue;
                JsonObject profile = profileElement.getAsJsonObject();
                if (selectedProfile == null) selectedProfile = profile;
                if (booleanAt(profile, "selected", false)) {
                    selectedProfile = profile;
                    break;
                }
            }
        }
        JsonObject members = objectAt(selectedProfile, "members");
        JsonObject member = members == null ? null : objectAt(members, uuid.toString().replace("-", ""));
        if (member == null && members != null) member = objectAt(members, uuid.toString());
        if (member == null) return null;

        JsonObject dungeons = objectAt(member, "dungeons");
        JsonObject dungeonTypes = objectAt(dungeons, "dungeon_types");
        JsonObject catacombs = objectAt(dungeonTypes, "catacombs");
        Floor floor = selectedFloor();
        JsonObject floorType = objectAt(dungeonTypes, floor.master() ? "master_catacombs" : "catacombs");
        Double cataXp = numberAt(catacombs, "experience");
        Long secrets = longAt(dungeons, "secrets");
        Long runs = totalRuns(objectAt(dungeonTypes, "catacombs"),
                objectAt(dungeonTypes, "master_catacombs"));
        String pb = readPbAt(objectAt(floorType, "fastest_time_s_plus"), String.valueOf(floor.number()));

        Integer skyblockLevel = null;
        JsonObject leveling = objectAt(member, "leveling");
        Long levelingExperience = longAt(leveling, "experience");
        if (levelingExperience != null) skyblockLevel = (int) (levelingExperience / 100);

        JsonObject accessoryStorage = objectAt(member, "accessory_bag_storage");
        Long magicalPower = longAt(accessoryStorage, "magical_power");
        String selectedPower = stringAt(accessoryStorage, "selected_power");
        String tunings = readTunings(objectAt(objectAt(accessoryStorage, "tuning"), "slot_0"));
        return new HypixelData(cataXp, secrets, runs, pb, skyblockLevel, magicalPower, selectedPower, tunings);
    }

    private static String httpGet(String url, String apiKey, String source)
            throws IOException, InterruptedException {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .GET();
        if (apiKey != null && !apiKey.isBlank()) request.header("API-Key", apiKey);
        HttpResponse<String> response = HTTP.send(
                request.build(),
                HttpResponse.BodyHandlers.ofString(java.nio.charset.StandardCharsets.UTF_8)
        );
        if (response.statusCode() != 200) {
            String reason = source + " returned HTTP " + response.statusCode();
            try {
                JsonObject body = parseObject(response.body());
                String detail = stringAt(body, "cause", stringAt(body, "message"));
                if (detail != null && !detail.isBlank()) reason += ": " + detail;
            } catch (IOException ignored) {
            }
            throw new IOException(reason + ".");
        }
        return response.body();
    }

    private static JsonObject parseObject(String json) throws IOException {
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (parsed.isJsonObject()) return parsed.getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("The server returned malformed JSON.", e);
        }
        throw new IOException("The server response was not a JSON object.");
    }

    private static UUID normalizeUuid(String value) throws IOException {
        if (value == null) throw new IOException("The profile response did not contain a UUID.");
        String hex = value.replace("-", "").trim().toLowerCase(Locale.ROOT);
        if (!hex.matches("[0-9a-f]{32}")) throw new IOException("The profile response contained an invalid UUID.");
        return UUID.fromString(hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-"
                + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-" + hex.substring(20));
    }

    private static String readSbdPb(JsonObject dungeons, Floor floor) {
        JsonObject pb = objectAt(dungeons, "pb");
        if (pb == null) return null;
        String key = floor.master() ? "master_catacombs/" + floor.number() : "catacombs/7";
        JsonElement value = pathElement(pb, key);
        return formatPb(value);
    }

    private static String readPbAt(JsonObject pb, String floor) {
        return pb == null ? null : formatPb(pb.get(floor));
    }

    private static JsonElement pathElement(JsonObject root, String path) {
        JsonElement direct = root.get(path);
        if (direct != null) return direct;
        JsonElement current = root;
        for (String part : path.split("[/.]")) {
            if (current == null || !current.isJsonObject()) return null;
            current = current.getAsJsonObject().get(part);
        }
        return current;
    }

    private static String formatPb(JsonElement element) {
        if (element == null || element.isJsonNull()) return null;
        if (element.isJsonObject()) {
            JsonObject object = element.getAsJsonObject();
            JsonElement raw = object.has("raw") ? object.get("raw") : object.get("time");
            return formatPb(raw);
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            String value = element.getAsString().trim();
            try {
                long milliseconds = Long.parseLong(value);
                return milliseconds > 0 ? formatPb(milliseconds) : null;
            } catch (NumberFormatException ignored) {
                return value.isEmpty() ? null : value;
            }
        }
        Double milliseconds = numeric(element);
        return milliseconds == null || milliseconds <= 0 ? null : formatPb(Math.round(milliseconds));
    }

    private static String formatPb(long milliseconds) {
        long minutes = milliseconds / 60_000;
        double seconds = (milliseconds % 60_000) / 1000.0;
        return String.format(Locale.US, "%d:%05.2f", minutes, seconds);
    }

    private static Long totalRuns(JsonObject catacombs, JsonObject masterCatacombs) {
        Long regular = sumPlayCounts(catacombs);
        Long master = sumPlayCounts(masterCatacombs);
        return regular == null && master == null ? null : (regular == null ? 0 : regular) + (master == null ? 0 : master);
    }

    private static Long sumPlayCounts(JsonObject type) {
        if (type == null) return null;
        JsonElement count = type.get("times_played");
        if (count == null || count.isJsonNull()) count = type.get("tier_completions");
        return sumNumbers(count);
    }

    private static Long sumNumbers(JsonElement value) {
        if (value == null || value.isJsonNull()) return null;
        if (value.isJsonPrimitive()) return longNumber(value);
        if (value.isJsonArray()) {
            long sum = 0;
            for (JsonElement child : value.getAsJsonArray()) {
                Long number = longNumber(child);
                if (number != null) sum += number;
            }
            return sum;
        }
        if (value.isJsonObject()) {
            long sum = 0;
            for (JsonElement child : value.getAsJsonObject().asMap().values()) {
                Long number = longNumber(child);
                if (number != null) sum += number;
            }
            return sum;
        }
        return null;
    }

    private static String readTunings(JsonObject tunings) {
        if (tunings == null) return null;
        List<String> values = new ArrayList<>();
        for (Map.Entry<String, JsonElement> entry : tunings.entrySet()) {
            Double value = numeric(entry.getValue());
            if (value != null && value != 0.0) {
                values.add(entry.getKey() + ": " + formatNumber(value));
            }
        }
        return values.isEmpty() ? null : String.join(", ", values);
    }

    private static Double catacombsLevel(double xp) {
        double safeXp = Math.max(0.0, xp);
        for (int level = 0; level < CATACOMBS_XP.length - 1; level++) {
            double lower = CATACOMBS_XP[level];
            double upper = CATACOMBS_XP[level + 1];
            if (safeXp < upper) return level + (safeXp - lower) / (upper - lower);
        }
        return 50.0;
    }

    private static String formatStatsLine(String color, String label, String value) {
        return color + label + ": &f" + value;
    }

    private static void displayStats(Player player, StatsResult result) {
        player.sendSystemMessage(LegacyChatFormatter.parse(
                "&8&m------&r&8[&6Sud&7Addons&8]&m------&r"));

        StringBuilder nameLine = new StringBuilder();
        if (result.skyblockLevel() != null) {
            int level = Math.max(0, result.skyblockLevel());
            int colorIndex = Math.min(SKYBLOCK_LEVEL_COLORS.length - 1, level / 40);
            nameLine.append("&8[").append(SKYBLOCK_LEVEL_COLORS[colorIndex])
                    .append(level).append("&8] ");
        }
        nameLine.append("&f").append(result.name()).append("&8");
        player.sendSystemMessage(LegacyChatFormatter.parse(nameLine.toString()));

        if (SudConfig.showCataLevel && result.cataLevel() != null) {
            player.sendSystemMessage(LegacyChatFormatter.parse(
                    formatStatsLine("&9", "Cata", String.format(Locale.US, "%.2f", result.cataLevel()))));
        }
        if (SudConfig.showSPlusPb) {
            player.sendSystemMessage(LegacyChatFormatter.parse(
                    "&cPB: &f" + result.pb() + "&8 (&f" + result.floor() + "&8)"));
        }
        if (SudConfig.showSecrets && result.secrets() != null) {
            String average = result.runs() == null || result.runs() <= 0
                    ? "N/A"
                    : String.format(Locale.US, "%.1f", result.secrets() / (double) result.runs());
            player.sendSystemMessage(LegacyChatFormatter.parse(
                    "&bSecrets: &f" + result.secrets() + "&8 (&f" + average + "/run&8)"));
        }
        if (SudConfig.showMagicalPower && result.magicalPower() != null) {
            player.sendSystemMessage(LegacyChatFormatter.parse(
                    formatStatsLine("&d", "Magical Power", String.valueOf(result.magicalPower()))));
        }

        MutableComponent copy = LegacyChatFormatter.parse("&7&l[Copy]");
        Style copyStyle = copy.getStyle()
                .withClickEvent(new ClickEvent.SuggestCommand(copyableStats(result)))
                .withHoverEvent(new HoverEvent.ShowText(Component.literal("Click to put in chat to copy")));
        copy.setStyle(copyStyle);
        MutableComponent profileViewer = LegacyChatFormatter.parse("&7&l[/pv]");
        profileViewer.setStyle(profileViewer.getStyle()
                .withClickEvent(new ClickEvent.RunCommand("/pv " + result.name())));
        player.sendSystemMessage(Component.empty().append(copy).append(Component.literal(" ")).append(profileViewer));
        player.sendSystemMessage(LegacyChatFormatter.parse("&8&m----------------------"));
    }

    private static String copyableStats(StatsResult result) {
        StringBuilder copy = new StringBuilder("[Sud]");
        if (result.skyblockLevel() != null) copy.append(" [").append(result.skyblockLevel()).append(']');
        copy.append(' ').append(result.name());
        if (SudConfig.showCataLevel && result.cataLevel() != null) {
            copy.append(" | Cata ").append(String.format(Locale.US, "%.2f", result.cataLevel()));
        }
        if (SudConfig.showSPlusPb) copy.append(" | ").append(result.pb()).append(" (").append(result.floor()).append(')');
        if (SudConfig.showSecrets && result.secrets() != null) {
            String average = result.runs() == null || result.runs() <= 0
                    ? "N/A"
                    : String.format(Locale.US, "%.1f", result.secrets() / (double) result.runs());
            copy.append(" | ").append(result.secrets()).append(" (").append(average).append(" per run)");
        }
        if (SudConfig.showMagicalPower && result.magicalPower() != null) {
            copy.append(" | ").append(result.magicalPower()).append(" MP");
        }
        return copy.toString();
    }

    private static String powerTestMessage(String name, Long magicalPower, String selectedPower, String tunings) {
        return "[Sud] " + name + ": Magical Power: " + (magicalPower == null ? "N/A" : magicalPower)
                + " | Selected Power: " + orNotAvailable(selectedPower)
                + " | Tunings: " + orNotAvailable(tunings);
    }

    private static void sendPartyMessage(Player player, String message) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft != null && minecraft.player == player && minecraft.getConnection() != null) {
            minecraft.getConnection().sendCommand("pc " + message);
        }
    }

    private static void reportError(String message) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) return;
        minecraft.execute(() -> {
            if (minecraft.player != null) {
                minecraft.player.sendSystemMessage(Component.literal("§6[SudAddons] §c" + message));
            }
        });
    }

    private static void debug(String message) {
        if (SudConfig.statsDebugMode) LOGGER.debug("[Stats] {}", message);
    }

    private static String messageOf(Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank() ? exception.getClass().getSimpleName() : message;
    }

    private static boolean isLocalPlayer(String name) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft != null && minecraft.player != null
                && minecraft.player.getName().getString().equalsIgnoreCase(name);
    }

    private static String stripFormatting(String text) {
        return text.replaceAll("(?i)§[0-9A-FK-ORX]", "");
    }

    private static boolean isPlayerName(String name) {
        return name != null && PLAYER_NAME.matcher(name.trim()).matches();
    }

    private static String orSender(String requestedPlayer, String sender) {
        return requestedPlayer == null || requestedPlayer.isBlank() ? sender : requestedPlayer;
    }

    private static Floor selectedFloor() {
        return switch (SudConfig.selectedDungeonFloor == null
                ? "M7"
                : SudConfig.selectedDungeonFloor.toUpperCase(Locale.ROOT)) {
            case "F7" -> new Floor("F7", false, 7);
            case "M4" -> new Floor("M4", true, 4);
            case "M5" -> new Floor("M5", true, 5);
            case "M6" -> new Floor("M6", true, 6);
            default -> new Floor("M7", true, 7);
        };
    }

    private static JsonObject objectAt(JsonObject object, String key) {
        if (object == null) return null;
        JsonElement value = object.get(key);
        return value != null && value.isJsonObject() ? value.getAsJsonObject() : null;
    }

    private static JsonArray arrayAt(JsonObject object, String key) {
        if (object == null) return null;
        JsonElement value = object.get(key);
        return value != null && value.isJsonArray() ? value.getAsJsonArray() : null;
    }

    private static String stringAt(JsonObject object, String key) {
        if (object == null) return null;
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString()
                : null;
    }

    private static String stringAt(JsonObject object, String key, String fallback) {
        String value = stringAt(object, key);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static boolean booleanAt(JsonObject object, String key, boolean fallback) {
        if (object == null) return fallback;
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean()
                ? value.getAsBoolean()
                : fallback;
    }

    private static Double numberAt(JsonObject object, String key) {
        return object == null ? null : numeric(object.get(key));
    }

    private static Long longAt(JsonObject object, String key) {
        if (object == null) return null;
        return longNumber(object.get(key));
    }

    private static Double numeric(JsonElement element) {
        if (element == null || !element.isJsonPrimitive()) return null;
        if (!element.getAsJsonPrimitive().isNumber() && !element.getAsJsonPrimitive().isString()) return null;
        try {
            double number = element.getAsDouble();
            return Double.isFinite(number) ? number : null;
        } catch (NumberFormatException | IllegalStateException e) {
            return null;
        }
    }

    private static Long longNumber(JsonElement element) {
        Double number = numeric(element);
        return number == null ? null : number.longValue();
    }

    private static String formatNumber(double value) {
        return value == Math.rint(value)
                ? Long.toString((long) value)
                : String.format(Locale.US, "%s", value);
    }

    private static String orNotAvailable(String value) {
        return value == null || value.isBlank() ? "N/A" : value;
    }

    private record Floor(String name, boolean master, int number) {}

    private record ResolvedPlayer(UUID uuid, String name) {}

    private record HypixelData(
            Double cataXp,
            Long secrets,
            Long runs,
            String pb,
            Integer skyblockLevel,
            Long magicalPower,
            String selectedPower,
            String tunings
    ) {}

    private record StatsResult(
            String name,
            Integer skyblockLevel,
            Double cataLevel,
            String pb,
            String floor,
            Long secrets,
            Long runs,
            Long magicalPower,
            String error
    ) {}
}
