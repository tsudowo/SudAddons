package com.sudaddons.updater;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sudaddons.config.SudConfig;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ReleaseUpdateChecker {
    private static final Logger LOGGER = LoggerFactory.getLogger(ReleaseUpdateChecker.class);
    private static final URI GITHUB_API = URI.create("https://api.github.com");
    private static final Pattern REPOSITORY_PART = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");
    private static final Pattern ASSET_NAME = Pattern.compile("(?i)^SudAddons-[A-Za-z0-9._+-]+\\.jar$");
    private static final Pattern VERSION = Pattern.compile(
            "(?i)^v?([0-9]+(?:\\.[0-9]+)*)(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?"
                    + "(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?$"
    );
    private static final Set<String> DOWNLOAD_HOSTS = Set.of(
            "github.com",
            "release-assets.githubusercontent.com",
            "objects.githubusercontent.com"
    );
    private static final long MAX_ASSET_BYTES = 100L * 1024L * 1024L;
    private static final AtomicBoolean CHECK_STARTED = new AtomicBoolean();
    private static final AtomicReference<String> PENDING_NOTICE = new AtomicReference<>();
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "SudAddons-Release-Checker");
        thread.setDaemon(true);
        return thread;
    });
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private ReleaseUpdateChecker() {}

    public static void checkForUpdates() {
        if (!SudConfig.autoUpdateFromReleases || !CHECK_STARTED.compareAndSet(false, true)) return;
        EXECUTOR.execute(ReleaseUpdateChecker::runCheck);
    }

    public static void showPendingNotice(Minecraft minecraft) {
        if (minecraft.player == null) return;
        String notice = PENDING_NOTICE.getAndSet(null);
        if (notice != null) {
            minecraft.player.sendSystemMessage(Component.literal(notice));
        }
    }

    private static void runCheck() {
        try {
            checkForRelease();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            queueNotice("§c[SudAddons] GitHub release check was interrupted.");
        } catch (Exception e) {
            LOGGER.warn("Could not check SudAddons GitHub releases.", e);
            queueNotice("§c[SudAddons] GitHub release check failed. Verify the repo settings, network, and token.");
        }
    }

    private static void checkForRelease() throws IOException, InterruptedException {
        String owner = validateRepositoryPart(SudConfig.githubRepoOwner, "owner");
        String repository = validateRepositoryPart(SudConfig.githubRepoName, "name");
        String token = SudConfig.githubToken == null ? "" : SudConfig.githubToken.trim();
        if (token.contains("\r") || token.contains("\n")) {
            throw new IOException("GitHub token contains invalid characters.");
        }

        String currentVersion = readCurrentModVersion();
        URI releaseUri = GITHUB_API.resolve("/repos/" + owner + "/" + repository + "/releases/latest");
        HttpRequest.Builder request = HttpRequest.newBuilder(releaseUri)
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("User-Agent", "SudAddons-Release-Checker")
                .GET();
        addAuthorization(request, token);

        HttpResponse<String> response = HTTP.send(
                request.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
        );
        if (response.statusCode() != 200) {
            throw new IOException("GitHub returned HTTP " + response.statusCode()
                    + "; check the repo owner/name and githubToken for private repositories.");
        }

        JsonObject release = JsonParser.parseString(response.body()).getAsJsonObject();
        String tag = requiredString(release, "tag_name");
        ParsedVersion latest = parseVersion(tag);
        ParsedVersion current = parseVersion(currentVersion);
        if (latest == null || current == null) {
            throw new IOException("Could not compare the release tag with the installed mod version.");
        }
        if (latest.compareTo(current) <= 0) return;

        Asset asset = findJarAsset(release);
        if (asset == null) {
            queueNotice("§e[SudAddons] Release " + tag + " is newer, but has no SudAddons-*.jar asset.");
            return;
        }
        if (asset.size() <= 0 || asset.size() > MAX_ASSET_BYTES) {
            throw new IOException("Release asset size is missing or exceeds the 100 MB safety limit.");
        }

        Path updatesDirectory = FabricLoader.getInstance().getConfigDir()
                .resolve("sudaddons")
                .resolve("updates")
                .toAbsolutePath()
                .normalize();
        Files.createDirectories(updatesDirectory);
        Path destination = updatesDirectory.resolve(asset.name()).normalize();
        if (!destination.getParent().equals(updatesDirectory)) {
            throw new IOException("Release asset name is not a safe file name.");
        }

        Path temporaryFile = Files.createTempFile(updatesDirectory, ".sudaddons-update-", ".part");
        try {
            downloadAsset(owner, repository, asset, token, temporaryFile);
            long downloadedSize = Files.size(temporaryFile);
            if (downloadedSize == 0 || downloadedSize != asset.size()) {
                throw new IOException("Downloaded release asset size did not match GitHub metadata.");
            }
            verifyModJar(temporaryFile);
            moveIntoPlace(temporaryFile, destination);
        } finally {
            Files.deleteIfExists(temporaryFile);
        }

        queueNotice("§6[SudAddons] Downloaded " + asset.name()
                + " to config/sudaddons/updates/. Restart using this staged JAR to apply the update.");
    }

    private static void downloadAsset(
            String owner,
            String repository,
            Asset asset,
            String token,
            Path destination
    ) throws IOException, InterruptedException {
        URI uri = GITHUB_API.resolve(
                "/repos/" + owner + "/" + repository + "/releases/assets/" + asset.id()
        );
        boolean sendToken = !token.isEmpty();

        for (int redirects = 0; redirects <= 3; redirects++) {
            HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofMinutes(2))
                    .header("Accept", "application/octet-stream")
                    .header("User-Agent", "SudAddons-Release-Checker")
                    .GET();
            if (sendToken) addAuthorization(request, token);

            HttpResponse<Path> response = HTTP.send(
                    request.build(),
                    HttpResponse.BodyHandlers.ofFile(destination)
            );
            int status = response.statusCode();
            if (status == 200) return;

            if (status >= 300 && status < 400 && redirects < 3) {
                String location = response.headers().firstValue("Location")
                        .orElseThrow(() -> new IOException("GitHub asset redirect had no location."));
                URI redirectedUri = uri.resolve(location);
                String host = redirectedUri.getHost();
                if (!"https".equalsIgnoreCase(redirectedUri.getScheme())
                        || host == null
                        || !DOWNLOAD_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
                    throw new IOException("GitHub returned an unsafe asset download redirect.");
                }
                Files.deleteIfExists(destination);
                uri = redirectedUri;
                sendToken = false;
                continue;
            }

            Files.deleteIfExists(destination);
            throw new IOException("GitHub asset download returned HTTP " + status + ".");
        }
        throw new IOException("GitHub returned too many asset download redirects.");
    }

    private static Asset findJarAsset(JsonObject release) throws IOException {
        JsonElement assetsElement = release.get("assets");
        if (assetsElement == null || !assetsElement.isJsonArray()) {
            throw new IOException("GitHub release did not contain an asset list.");
        }

        JsonArray assets = assetsElement.getAsJsonArray();
        List<Asset> candidates = new ArrayList<>();
        for (JsonElement element : assets) {
            if (!element.isJsonObject()) continue;
            JsonObject candidate = element.getAsJsonObject();
            String name = optionalString(candidate, "name");
            if (name == null || !ASSET_NAME.matcher(name).matches()) continue;
            String lowerName = name.toLowerCase(Locale.ROOT);
            if (lowerName.contains("-sources.jar") || lowerName.contains("-javadoc.jar")) continue;
            if (!candidate.has("id") || !candidate.has("size")) continue;
            candidates.add(new Asset(name, candidate.get("id").getAsLong(), candidate.get("size").getAsLong()));
        }

        if (candidates.isEmpty()) return null;
        return candidates.getFirst();
    }

    private static void verifyModJar(Path file) throws IOException {
        try (JarFile jar = new JarFile(file.toFile())) {
            var metadataEntry = jar.getJarEntry("fabric.mod.json");
            if (metadataEntry == null) {
                throw new IOException("Downloaded asset is not a Fabric mod JAR.");
            }
            try (InputStream input = jar.getInputStream(metadataEntry);
                 InputStreamReader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                JsonObject metadata = JsonParser.parseReader(reader).getAsJsonObject();
                if (!"sudaddons".equals(optionalString(metadata, "id"))) {
                    throw new IOException("Downloaded JAR does not identify itself as SudAddons.");
                }
            }
        } catch (RuntimeException e) {
            throw new IOException("Downloaded release asset is not a valid SudAddons JAR.", e);
        }
    }

    private static String readCurrentModVersion() throws IOException {
        var modContainer = FabricLoader.getInstance().getModContainer("sudaddons")
                .orElseThrow(() -> new IOException("Could not read the installed SudAddons mod metadata."));
        return modContainer.getMetadata().getVersion().getFriendlyString();
    }

    private static ParsedVersion parseVersion(String value) {
        Matcher matcher = VERSION.matcher(value);
        if (!matcher.matches()) return null;

        List<java.math.BigInteger> core = new ArrayList<>();
        for (String part : matcher.group(1).split("\\.")) {
            core.add(new java.math.BigInteger(part));
        }
        List<String> prerelease = matcher.group(2) == null
                ? List.of()
                : List.of(matcher.group(2).split("\\."));
        return new ParsedVersion(core, prerelease);
    }

    private static String validateRepositoryPart(String value, String label) throws IOException {
        if (value == null || !REPOSITORY_PART.matcher(value).matches()) {
            throw new IOException("GitHub repository " + label + " is invalid in SudAddons config.");
        }
        return value;
    }

    private static String requiredString(JsonObject object, String key) throws IOException {
        String value = optionalString(object, key);
        if (value == null || value.isBlank()) {
            throw new IOException("GitHub release metadata is missing " + key + ".");
        }
        return value;
    }

    private static String optionalString(JsonObject object, String key) {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) return null;
        return value.getAsString();
    }

    private static void addAuthorization(HttpRequest.Builder request, String token) {
        if (!token.isEmpty()) request.header("Authorization", "Bearer " + token);
    }

    private static void moveIntoPlace(Path source, Path destination) throws IOException {
        try {
            Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void queueNotice(String notice) {
        PENDING_NOTICE.compareAndSet(null, notice);
    }

    private record Asset(String name, long id, long size) {}

    private record ParsedVersion(List<java.math.BigInteger> core, List<String> prerelease)
            implements Comparable<ParsedVersion> {
        @Override
        public int compareTo(ParsedVersion other) {
            int coreCount = Math.max(core.size(), other.core.size());
            for (int i = 0; i < coreCount; i++) {
                java.math.BigInteger left = i < core.size() ? core.get(i) : java.math.BigInteger.ZERO;
                java.math.BigInteger right = i < other.core.size() ? other.core.get(i) : java.math.BigInteger.ZERO;
                int comparison = left.compareTo(right);
                if (comparison != 0) return comparison;
            }
            if (prerelease.isEmpty()) return other.prerelease.isEmpty() ? 0 : 1;
            if (other.prerelease.isEmpty()) return -1;

            int preCount = Math.min(prerelease.size(), other.prerelease.size());
            for (int i = 0; i < preCount; i++) {
                String left = prerelease.get(i);
                String right = other.prerelease.get(i);
                boolean leftNumeric = left.matches("\\d+");
                boolean rightNumeric = right.matches("\\d+");
                int comparison;
                if (leftNumeric && rightNumeric) {
                    comparison = new java.math.BigInteger(left).compareTo(new java.math.BigInteger(right));
                } else if (leftNumeric != rightNumeric) {
                    comparison = leftNumeric ? -1 : 1;
                } else {
                    comparison = left.compareTo(right);
                }
                if (comparison != 0) return comparison;
            }
            return Integer.compare(prerelease.size(), other.prerelease.size());
        }
    }
}
