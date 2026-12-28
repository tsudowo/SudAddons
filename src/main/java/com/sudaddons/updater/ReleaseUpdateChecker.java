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
import java.util.stream.Stream;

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
    private static final AtomicBoolean AUTO_CHECK_STARTED = new AtomicBoolean();
    private static final AtomicBoolean CHECK_IN_PROGRESS = new AtomicBoolean();
    private static final AtomicReference<String> PENDING_NOTICE = new AtomicReference<>();
    private static final AtomicReference<Path> STAGED_JAR = new AtomicReference<>();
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
        if (!SudConfig.autoUpdateFromReleases || !AUTO_CHECK_STARTED.compareAndSet(false, true)) return;
        startCheck(false);
    }

    public static boolean checkForUpdatesManually() {
        return startCheck(true);
    }

    private static boolean startCheck(boolean manual) {
        if (!CHECK_IN_PROGRESS.compareAndSet(false, true)) return false;
        EXECUTOR.execute(() -> {
            try {
                runCheck(manual);
            } finally {
                CHECK_IN_PROGRESS.set(false);
            }
        });
        return true;
    }

    public static void showPendingNotice(Minecraft minecraft) {
        if (minecraft.player == null) return;
        String notice = PENDING_NOTICE.getAndSet(null);
        if (notice != null) {
            minecraft.player.sendSystemMessage(Component.literal(notice));
        }
    }

    public static void applyStagedUpdateOnClose() {
        Path stagedJar = STAGED_JAR.getAndSet(null);
        if (stagedJar == null) return;
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            LOGGER.info("Skipping staged update application because automatic replacement is supported on Windows only.");
            return;
        }

        Path script = null;
        try {
            Path updatesDirectory = FabricLoader.getInstance().getConfigDir()
                    .resolve("sudaddons")
                    .resolve("updates")
                    .toRealPath();
            stagedJar = stagedJar.toRealPath();
            if (!stagedJar.getParent().equals(updatesDirectory) || Files.size(stagedJar) <= 0) {
                throw new IOException("The staged update is missing or outside the SudAddons updates directory.");
            }

            String stagedVersion = readModJarVersion(stagedJar);
            String currentVersion = readCurrentModVersion();
            ParsedVersion staged = parseVersion(stagedVersion);
            ParsedVersion current = parseVersion(currentVersion);
            if (staged == null || current == null || staged.compareTo(current) <= 0) {
                LOGGER.info("Skipping staged SudAddons update because it is not newer than the installed version.");
                return;
            }

            Path currentJar = findRunningModJar();
            if (currentJar == null) return;
            Path modsDirectory = currentJar.getParent();
            String stagedName = stagedJar.getFileName().toString();
            Path destination = modsDirectory.resolve(stagedName);
            if (Files.exists(destination) && !destination.equals(currentJar)) {
                throw new IOException("Refusing to overwrite an existing SudAddons JAR in the mods directory.");
            }

            Path latestLog = FabricLoader.getInstance().getGameDir().resolve("logs").resolve("latest.log");
            Files.createDirectories(updatesDirectory);
            script = Files.createTempFile(updatesDirectory, "apply-sudaddons-", ".ps1");
            String scriptContents = createApplyScript(
                    stagedJar, currentJar, destination, latestLog, ProcessHandle.current().pid()
            );
            Files.write(script, ("\uFEFF" + scriptContents).getBytes(StandardCharsets.UTF_8));

            new ProcessBuilder(
                    "powershell.exe",
                    "-NoProfile",
                    "-NonInteractive",
                    "-WindowStyle",
                    "Hidden",
                    "-ExecutionPolicy",
                    "Bypass",
                    "-File",
                    script.toString()
            )
                    .directory(updatesDirectory.toFile())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            LOGGER.info("Launched detached updater to apply SudAddons {} after the game exits.", stagedVersion);
        } catch (Exception e) {
            LOGGER.warn("Could not schedule the staged SudAddons update; the running JAR was left untouched.", e);
            if (script != null) {
                try {
                    Files.deleteIfExists(script);
                } catch (IOException cleanupError) {
                    LOGGER.warn("Could not remove the temporary SudAddons update script.", cleanupError);
                }
            }
        }
    }

    private static void runCheck(boolean manual) {
        try {
            checkForRelease(manual);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            queueNotice("§c[SudAddons] GitHub release check was interrupted.");
        } catch (Exception e) {
            LOGGER.warn("Could not check SudAddons GitHub releases.", e);
            queueNotice("§c[SudAddons] GitHub release check failed. Verify the repo settings, network, and token.");
        }
    }

    private static void checkForRelease(boolean manual) throws IOException, InterruptedException {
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
        ParsedVersion remoteVersion = parseVersion(tag);
        ParsedVersion current = parseVersion(currentVersion);
        if (remoteVersion == null || current == null) {
            LOGGER.debug("SudAddons release version comparison: currentVersion={}, remoteVersion={}, comparison=unparseable",
                    currentVersion, tag);
            LOGGER.warn("Could not compare current version {} with remote release {}; skipping update safely.",
                    currentVersion, tag);
            if (manual) {
                queueNotice("§c[SudAddons] Could not compare the installed and release versions; skipped the update.");
            }
            return;
        }
        int comparison = remoteVersion.compareTo(current);
        LOGGER.debug(
                "SudAddons release version comparison: currentVersion={} ({}), remoteVersion={} ({}), comparison={}",
                currentVersion,
                current.normalized(),
                tag,
                remoteVersion.normalized(),
                comparison
        );
        if (comparison <= 0) {
            if (manual) {
                queueNotice("§a[SudAddons] You are already running the latest release (v"
                        + currentVersion + ").");
            }
            return;
        }

        Asset asset = findJarAsset(release);
        if (asset == null) {
            queueNotice("§e[SudAddons] Release " + tag + " is newer, but has no SudAddons-*.jar asset.");
            return;
        }
        if (asset.size() <= 0 || asset.size() > MAX_ASSET_BYTES) {
            throw new IOException("Release asset size is missing or exceeds the 100 MB safety limit.");
        }
        if (isAlreadyInstalledInMods(asset)) {
            LOGGER.info("Skipping download of {} because a matching-sized JAR is already installed in mods.",
                    asset.name());
            if (manual) {
                queueNotice("§a[SudAddons] Release " + tag + " is already present in mods; skipped duplicate download.");
            }
            return;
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
            String downloadedVersion = readModJarVersion(temporaryFile);
            ParsedVersion packagedVersion = parseVersion(downloadedVersion);
            int packagedComparison = packagedVersion == null
                    ? 0
                    : packagedVersion.compareTo(current);
            LOGGER.debug(
                    "Downloaded JAR version comparison: currentVersion={} ({}), remoteVersion={} ({}), "
                            + "downloadedVersion={} ({}), comparison={}",
                    currentVersion,
                    current.normalized(),
                    tag,
                    remoteVersion.normalized(),
                    downloadedVersion,
                    packagedVersion == null ? "unparseable" : packagedVersion.normalized(),
                    packagedComparison
            );
            if (packagedVersion == null
                    || packagedComparison <= 0
                    || packagedVersion.compareTo(remoteVersion) != 0) {
                throw new IOException("Downloaded JAR version was not a parseable, matching newer release.");
            }
            moveIntoPlace(temporaryFile, destination);
            STAGED_JAR.set(destination.toAbsolutePath().normalize());
        } finally {
            Files.deleteIfExists(temporaryFile);
        }

        queueNotice("§6[SudAddons] Downloaded " + asset.name()
                + " to config/sudaddons/updates/. It will be applied automatically when the game closes.");
    }

    private static boolean isAlreadyInstalledInMods(Asset asset) throws IOException {
        Path modsDirectory = FabricLoader.getInstance().getGameDir()
                .resolve("mods")
                .toAbsolutePath()
                .normalize();
        Path installedJar = modsDirectory.resolve(asset.name()).normalize();
        if (!installedJar.getParent().equals(modsDirectory)
                || !Files.isRegularFile(installedJar)) {
            return false;
        }

        long installedSize = Files.size(installedJar);
        if (installedSize <= 0L || installedSize != asset.size()) {
            return false;
        }
        if (hasPendingSwapMarker(modsDirectory)) {
            LOGGER.debug("Not skipping {} because a SudAddons pending swap marker exists in mods.", asset.name());
            return false;
        }
        return true;
    }

    private static boolean hasPendingSwapMarker(Path modsDirectory) throws IOException {
        if (!Files.isDirectory(modsDirectory)) return false;
        try (Stream<Path> entries = Files.list(modsDirectory)) {
            return entries.map(path -> path.getFileName().toString().toLowerCase(Locale.ROOT))
                    .anyMatch(name -> name.startsWith("sudaddons-")
                            && name.endsWith(".jar.sudaddons-pending"));
        }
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

    private static String readModJarVersion(Path file) throws IOException {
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
                String version = optionalString(metadata, "version");
                if (version == null || parseVersion(version) == null) {
                    throw new IOException("SudAddons JAR does not contain a valid version.");
                }
                return version;
            }
        } catch (RuntimeException e) {
            throw new IOException("Downloaded release asset is not a valid SudAddons JAR.", e);
        }
    }

    private static Path findRunningModJar() throws IOException {
        var container = FabricLoader.getInstance().getModContainer("sudaddons")
                .orElseThrow(() -> new IOException("Could not locate the loaded SudAddons mod."));
        List<Path> candidates = new ArrayList<>();
        for (Path originPath : container.getOrigin().getPaths()) {
            Path path = originPath.toAbsolutePath().normalize();
            if (Files.isDirectory(path)) {
                LOGGER.info("Skipping automatic update application because SudAddons was loaded from a directory.");
                return null;
            }
            if (!Files.isRegularFile(path)
                    || !ASSET_NAME.matcher(path.getFileName().toString()).matches()) {
                continue;
            }
            String lowerName = path.getFileName().toString().toLowerCase(Locale.ROOT);
            if (lowerName.contains("-sources.jar") || lowerName.contains("-javadoc.jar")) continue;
            Path parent = path.getParent();
            if (parent != null && parent.getFileName() != null
                    && "mods".equalsIgnoreCase(parent.getFileName().toString())) {
                candidates.add(path.toRealPath());
            }
        }
        if (candidates.size() != 1) {
            throw new IOException("Could not uniquely locate the loaded SudAddons JAR in the mods directory.");
        }
        return candidates.getFirst();
    }

    private static String createApplyScript(
            Path stagedJar,
            Path currentJar,
            Path destination,
            Path latestLog,
            long processId
    ) {
        return """
                $ErrorActionPreference = 'Stop'
                $gamePid = %d
                $staged = %s
                $current = %s
                $destination = %s
                $temporary = $destination + '.sudaddons-pending'
                $backup = $current + '.sudaddons-backup'
                $logPath = %s
                $scriptPath = $MyInvocation.MyCommand.Path
                function Write-UpdateLog([string]$message) {
                    try {
                        Add-Content -LiteralPath $logPath -Value ("[SudAddons updater] " + (Get-Date -Format 'yyyy-MM-dd HH:mm:ss') + " " + $message) -Encoding UTF8
                    } catch {}
                }
                try {
                    while (Get-Process -Id $gamePid -ErrorAction SilentlyContinue) {
                        Start-Sleep -Milliseconds 500
                    }
                    if (!(Test-Path -LiteralPath $staged -PathType Leaf)) { throw 'The staged JAR is missing.' }
                    $expectedLength = (Get-Item -LiteralPath $staged).Length
                    if ($expectedLength -le 0) { throw 'The staged JAR is empty.' }
                    if ((Test-Path -LiteralPath $destination -PathType Leaf) -and ($destination -ne $current)) {
                        throw 'A SudAddons JAR already exists at the update destination.'
                    }
                    if (Test-Path -LiteralPath $backup) { throw 'A previous update backup already exists.' }
                    if (Test-Path -LiteralPath $temporary) { Remove-Item -LiteralPath $temporary -Force }
                    Copy-Item -LiteralPath $staged -Destination $temporary
                    if ((Get-Item -LiteralPath $temporary).Length -ne $expectedLength) {
                        throw 'The copied update JAR size did not match the staged file.'
                    }
                    Move-Item -LiteralPath $current -Destination $backup
                    try {
                        Move-Item -LiteralPath $temporary -Destination $destination
                    } catch {
                        if ((Test-Path -LiteralPath $backup) -and !(Test-Path -LiteralPath $destination)) {
                            Move-Item -LiteralPath $backup -Destination $current
                        }
                        throw
                    }
                    Remove-Item -LiteralPath $backup -Force
                    Remove-Item -LiteralPath $staged -Force
                    Write-UpdateLog 'Applied staged SudAddons update successfully.'
                } catch {
                    if ((Test-Path -LiteralPath $backup) -and !(Test-Path -LiteralPath $current) -and !(Test-Path -LiteralPath $destination)) {
                        try { Move-Item -LiteralPath $backup -Destination $current } catch {}
                    }
                    Write-UpdateLog ('Update application failed: ' + $_.Exception.Message)
                } finally {
                    if (Test-Path -LiteralPath $temporary) {
                        try { Remove-Item -LiteralPath $temporary -Force } catch {}
                    }
                    Start-Sleep -Milliseconds 100
                    try { Remove-Item -LiteralPath $scriptPath -Force } catch {
                        Write-UpdateLog 'Could not remove the temporary update script.'
                    }
                }
                """.formatted(
                processId,
                powershellQuote(stagedJar.toString()),
                powershellQuote(currentJar.toString()),
                powershellQuote(destination.toString()),
                powershellQuote(latestLog.toString())
        );
    }

    private static String powershellQuote(String value) {
        return "'" + value.replace("'", "''") + "'";
    }

    private static String readCurrentModVersion() throws IOException {
        var modContainer = FabricLoader.getInstance().getModContainer("sudaddons")
                .orElseThrow(() -> new IOException("Could not read the installed SudAddons mod metadata."));
        return modContainer.getMetadata().getVersion().getFriendlyString();
    }

    private static ParsedVersion parseVersion(String value) {
        if (value == null) return null;
        Matcher matcher = VERSION.matcher(value.trim());
        if (!matcher.matches()) return null;

        List<java.math.BigInteger> core = new ArrayList<>();
        for (String part : matcher.group(1).split("\\.")) {
            core.add(new java.math.BigInteger(part));
        }
        List<String> prerelease = new ArrayList<>();
        if (matcher.group(2) != null) {
            for (String identifier : matcher.group(2).split("\\.")) {
                prerelease.add(identifier.matches("\\d+")
                        ? new java.math.BigInteger(identifier).toString()
                        : identifier);
            }
        }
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
        String normalized() {
            StringBuilder version = new StringBuilder();
            for (java.math.BigInteger part : core) {
                if (!version.isEmpty()) version.append('.');
                version.append(part);
            }
            if (!prerelease.isEmpty()) {
                version.append('-').append(String.join(".", prerelease));
            }
            return version.toString();
        }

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
