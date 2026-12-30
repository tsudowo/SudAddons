package com.sudaddons.cosmetics;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sudaddons.config.SudConfig;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.TextColor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class CosmeticsManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(CosmeticsManager.class);
    private static final String DEFAULT_URL =
            "https://api.github.com/repos/tsudowo/SudAddons/contents/cosmetics.json?ref=master";
    private static final Path CACHE_PATH = FabricLoader.getInstance().getConfigDir()
            .resolve("sudaddons")
            .resolve("cosmetics-cache.json");
    private static final Path ETAG_PATH = CACHE_PATH.resolveSibling("cosmetics-cache.etag");
    private static final long MANUAL_REFRESH_COOLDOWN_NANOS = Duration.ofMinutes(5).toNanos();
    private static final AtomicReference<Map<UUID, Cosmetic>> COSMETICS =
            new AtomicReference<>(Map.of());
    private static final AtomicBoolean REFRESH_IN_PROGRESS = new AtomicBoolean();
    private static final AtomicBoolean INITIALIZED = new AtomicBoolean();
    private static final AtomicBoolean HAS_VALID_CACHE = new AtomicBoolean();
    private static final AtomicLong LAST_MANUAL_REFRESH = new AtomicLong(Long.MIN_VALUE);
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "SudAddons-Cosmetics");
        thread.setDaemon(true);
        return thread;
    });
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private CosmeticsManager() {}

    public static void initialize() {
        if (!INITIALIZED.compareAndSet(false, true)) return;
        loadCache();
        startRefresh();
    }

    public static RefreshResult refreshManually() {
        if (!REFRESH_IN_PROGRESS.compareAndSet(false, true)) return RefreshResult.IN_PROGRESS;
        long now = System.nanoTime();
        long previous = LAST_MANUAL_REFRESH.get();
        if (previous != Long.MIN_VALUE && now - previous < MANUAL_REFRESH_COOLDOWN_NANOS) {
            REFRESH_IN_PROGRESS.set(false);
            return RefreshResult.COOLDOWN;
        }
        LAST_MANUAL_REFRESH.set(now);
        submitRefresh();
        return RefreshResult.STARTED;
    }

    public static Cosmetic get(UUID uuid) {
        return uuid == null ? null : COSMETICS.get().get(uuid);
    }

    public static Component buildName(String text, Cosmetic cosmetic, long nowMillis) {
        if (cosmetic == null) return Component.literal(text);
        String safeText = text == null ? "" : text;
        boolean rainbow = cosmetic.nameMode() == NameMode.RAINBOW
                || (cosmetic.nameMode() == NameMode.STATIC && cosmetic.rainbow());
        if (cosmetic.nameMode() == NameMode.STATIC && !rainbow) {
            return Component.literal(safeText).withStyle(
                    style -> style.withColor(TextColor.fromRgb(cosmetic.nameColor())));
        }

        MutableComponent result = Component.empty();
        int index = 0;
        for (int offset = 0; offset < safeText.length();) {
            int codePoint = safeText.codePointAt(offset);
            String character = new String(Character.toChars(codePoint));
            int rgb = cosmetic.nameMode() == NameMode.WAVE
                    ? waveColor(cosmetic, index, nowMillis)
                    : rainbowColor(index, nowMillis);
            result.append(Component.literal(character)
                    .withStyle(style -> style.withColor(TextColor.fromRgb(rgb))));
            offset += Character.charCount(codePoint);
            index++;
        }
        return result;
    }

    public static String stripLegacyCodes(String text) {
        return text.replaceAll("(?i)§[0-9A-FK-ORX]", "");
    }

    private static boolean startRefresh() {
        if (!REFRESH_IN_PROGRESS.compareAndSet(false, true)) return false;
        submitRefresh();
        return true;
    }

    private static void submitRefresh() {
        EXECUTOR.execute(() -> {
            try {
                fetch();
            } finally {
                REFRESH_IN_PROGRESS.set(false);
            }
        });
    }

    private static void loadCache() {
        if (!Files.isRegularFile(CACHE_PATH)) return;
        try {
            String payload = Files.readString(CACHE_PATH, StandardCharsets.UTF_8);
            COSMETICS.set(parse(payload));
            HAS_VALID_CACHE.set(true);
            LOGGER.info("Loaded cached cosmetics for {} players.", COSMETICS.get().size());
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not load the cached cosmetics payload.", e);
        }
    }

    private static void fetch() {
        try {
            URI uri = validateUrl(SudConfig.cosmeticsRawUrl);
            boolean githubApi = "api.github.com".equalsIgnoreCase(uri.getHost());
            HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(20))
                    .header("Accept", githubApi ? "application/vnd.github.raw+json" : "application/json")
                    .header("User-Agent", "SudAddons-Cosmetics")
                    .GET();
            if (githubApi) request.header("X-GitHub-Api-Version", "2022-11-28");
            if (githubApi && SudConfig.githubToken != null && !SudConfig.githubToken.isBlank()) {
                request.header("Authorization", "Bearer " + SudConfig.githubToken.trim());
            }
            String etag = readEtag(uri);
            if (HAS_VALID_CACHE.get() && etag != null) {
                request.header("If-None-Match", etag);
            }

            HttpResponse<String> response = HTTP.send(
                    request.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            if (response.statusCode() == 304) {
                if (!HAS_VALID_CACHE.get()) {
                    throw new IOException("GitHub returned 304 without a valid local cosmetics cache.");
                }
                return;
            }
            if (response.statusCode() != 200) {
                throw new IOException("Cosmetics download returned HTTP " + response.statusCode() + ".");
            }

            Map<UUID, Cosmetic> parsed = parse(response.body());
            COSMETICS.set(parsed);
            boolean payloadPersisted = false;
            try {
                persistPayload(response.body());
                HAS_VALID_CACHE.set(true);
                payloadPersisted = true;
            } catch (IOException e) {
                LOGGER.warn("Could not persist the latest cosmetics payload; it remains active until restart.", e);
            }
            if (payloadPersisted) {
                String newEtag = response.headers().firstValue("ETag").orElse(null);
                if (newEtag != null) writeEtag(uri, newEtag);
                else deleteEtag();
            }
            LOGGER.info("Loaded cosmetics for {} players from GitHub.", parsed.size());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOGGER.warn("Cosmetics download was interrupted; keeping the last valid payload.", e);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("Could not refresh cosmetics; keeping the last valid payload.", e);
        }
    }

    private static URI validateUrl(String configuredUrl) throws IOException {
        try {
            URI uri = URI.create(configuredUrl == null || configuredUrl.isBlank()
                    ? DEFAULT_URL
                    : configuredUrl.trim());
            String host = uri.getHost();
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || host == null
                    || (!"raw.githubusercontent.com".equalsIgnoreCase(host)
                    && !"api.github.com".equalsIgnoreCase(host))) {
                throw new IOException("Cosmetics URL must use HTTPS on raw.githubusercontent.com or api.github.com.");
            }
            return uri;
        } catch (IllegalArgumentException e) {
            throw new IOException("The configured cosmetics URL is invalid.", e);
        }
    }

    private static Map<UUID, Cosmetic> parse(String payload) throws IOException {
        JsonElement root;
        try {
            root = JsonParser.parseString(payload);
        } catch (RuntimeException e) {
            throw new IOException("The cosmetics payload is not valid JSON.", e);
        }
        if (!root.isJsonObject()) {
            throw new IOException("The cosmetics payload must be a UUID-keyed JSON object.");
        }

        JsonObject rootObject = root.getAsJsonObject();
        JsonObject players = rootObject;
        if (rootObject.has("players")) {
            JsonElement playersElement = rootObject.get("players");
            if (!playersElement.isJsonObject()) {
                throw new IOException("The cosmetics payload 'players' field must be a UUID-keyed object.");
            }
            players = playersElement.getAsJsonObject();
        }

        Map<UUID, Cosmetic> parsed = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : players.entrySet()) {
            UUID uuid;
            try {
                uuid = UUID.fromString(entry.getKey().toLowerCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IOException("Invalid UUID in cosmetics payload: " + entry.getKey(), e);
            }
            if (!entry.getValue().isJsonObject()) {
                throw new IOException("Cosmetics entry for " + entry.getKey() + " must be an object.");
            }
            parsed.put(uuid, parseCosmetic(entry.getValue().getAsJsonObject()));
        }
        return Map.copyOf(parsed);
    }

    private static Cosmetic parseCosmetic(JsonObject object) {
        String mode = stringValue(object, "nameMode", "static").toLowerCase(Locale.ROOT);
        NameMode nameMode = switch (mode) {
            case "wave" -> NameMode.WAVE;
            case "rainbow" -> NameMode.RAINBOW;
            default -> NameMode.STATIC;
        };
        return new Cosmetic(
                stringValue(object, "nameOverride", null),
                nameMode,
                booleanValue(object, "rainbow", false),
                colorValue(object, "nameColor", 0xFFFFFF),
                colorValue(object, "waveColorA", 0xFFD700),
                colorValue(object, "waveColorB", 0xFFFFFF),
                clampedNumber(object, "scale", 1.0, 0.5, 2.0),
                clampedNumber(object, "heightScale", 1.0, 0.5, 2.0),
                clampedNumber(object, "waveSpeed", 1.0, 0.1, 5.0),
                clampedNumber(object, "waveSpread", 0.35, 0.05, 2.0)
        );
    }

    private static int waveColor(Cosmetic cosmetic, int characterIndex, long nowMillis) {
        double phase = (nowMillis / 1000.0 * cosmetic.waveSpeed()
                - characterIndex * cosmetic.waveSpread()) * Math.PI * 2.0;
        double amount = (Math.cos(phase) + 1.0) * 0.5;
        return lerpColor(cosmetic.waveColorA(), cosmetic.waveColorB(), amount);
    }

    private static int rainbowColor(int characterIndex, long nowMillis) {
        float hue = (float) ((nowMillis * 0.0001 + characterIndex * 0.075) % 1.0);
        if (hue < 0.0f) hue += 1.0f;
        return java.awt.Color.HSBtoRGB(hue, 1.0f, 1.0f) & 0xFFFFFF;
    }

    private static int lerpColor(int from, int to, double amount) {
        int red = (int) Math.round(((from >> 16) & 0xFF) * (1.0 - amount) + ((to >> 16) & 0xFF) * amount);
        int green = (int) Math.round(((from >> 8) & 0xFF) * (1.0 - amount) + ((to >> 8) & 0xFF) * amount);
        int blue = (int) Math.round((from & 0xFF) * (1.0 - amount) + (to & 0xFF) * amount);
        return (red << 16) | (green << 8) | blue;
    }

    private static String stringValue(JsonObject object, String key, String fallback) {
        JsonElement value = object.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString()
                : fallback;
    }

    private static boolean booleanValue(JsonObject object, String key, boolean fallback) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) return fallback;
        return value.getAsBoolean();
    }

    private static int colorValue(JsonObject object, String key, int fallback) {
        String value = stringValue(object, key, null);
        if (value == null) return fallback;
        String hex = value.trim();
        if (hex.startsWith("#")) hex = hex.substring(1);
        else if (hex.startsWith("0x") || hex.startsWith("0X")) hex = hex.substring(2);
        if (hex.length() != 6) return fallback;
        try {
            return Integer.parseInt(hex, 16);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double clampedNumber(JsonObject object, String key, double fallback, double min, double max) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return fallback;
        try {
            double number = value.getAsDouble();
            return Double.isFinite(number) ? Math.max(min, Math.min(max, number)) : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String readEtag(URI uri) {
        if (!Files.isRegularFile(ETAG_PATH)) return null;
        try {
            java.util.List<String> lines = Files.readAllLines(ETAG_PATH, StandardCharsets.UTF_8);
            if (lines.size() != 2 || !uri.toString().equals(lines.getFirst())) return null;
            String etag = lines.get(1).trim();
            return !etag.isEmpty() && etag.length() <= 1024
                    && etag.indexOf('\r') < 0 && etag.indexOf('\n') < 0 ? etag : null;
        } catch (IOException e) {
            LOGGER.warn("Could not read the cached cosmetics ETag.", e);
            return null;
        }
    }

    private static void persistPayload(String payload) throws IOException {
        Files.createDirectories(CACHE_PATH.getParent());
        Path temporary = Files.createTempFile(CACHE_PATH.getParent(), "cosmetics-cache-", ".tmp");
        try {
            Files.writeString(temporary, payload, StandardCharsets.UTF_8);
            replaceAtomically(temporary, CACHE_PATH);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void writeEtag(URI uri, String etag) {
        if (etag.length() > 1024 || etag.indexOf('\r') >= 0 || etag.indexOf('\n') >= 0) {
            deleteEtag();
            return;
        }
        try {
            Files.writeString(ETAG_PATH, uri + System.lineSeparator() + etag, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("Could not persist the cosmetics ETag.", e);
        }
    }

    private static void deleteEtag() {
        try {
            Files.deleteIfExists(ETAG_PATH);
        } catch (IOException e) {
            LOGGER.warn("Could not remove the stale cosmetics ETag.", e);
        }
    }

    private static void replaceAtomically(Path source, Path destination) throws IOException {
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public enum RefreshResult {
        STARTED,
        IN_PROGRESS,
        COOLDOWN
    }

    public enum NameMode {
        STATIC,
        WAVE,
        RAINBOW
    }

    public record Cosmetic(
            String nameOverride,
            NameMode nameMode,
            boolean rainbow,
            int nameColor,
            int waveColorA,
            int waveColorB,
            double scale,
            double heightScale,
            double waveSpeed,
            double waveSpread
    ) {}
}
