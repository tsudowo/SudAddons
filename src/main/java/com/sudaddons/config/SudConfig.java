package com.sudaddons.config;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public final class SudConfig {
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("sudaddons.properties");
    private static final String DEFAULT_COSMETICS_URL =
            "https://api.github.com/repos/tsudowo/SudAddons/contents/cosmetics.json?ref=master";
    private static final String LEGACY_COSMETICS_URL =
            "https://raw.githubusercontent.com/tsudowo/SudAddons/master/cosmetics.json";

    public static int hudX = 12;
    public static int hudY = 48;
    public static double hudScale = 1.0;
    public static boolean autoUpdateFromReleases = false;
    public static String githubToken = "";
    public static String githubRepoOwner = "tsudowo";
    public static String githubRepoName = "SudAddons";
    public static String cosmeticsRawUrl = DEFAULT_COSMETICS_URL;
    public static boolean rendHelperEnabled = true;
    public static boolean hudEnabled = true;
    public static boolean devDummyMode = false;
    public static boolean debugChat = false;
    public static String hypixelApiKey = "";
    public static boolean statsDebugMode = false;
    public static boolean statsOnPartyJoin = true;
    public static boolean sendStatsToParty = true;
    public static boolean showCataLevel = true;
    public static boolean showSPlusPb = true;
    public static String selectedDungeonFloor = "M7";
    public static boolean showSecrets = true;
    public static boolean showMagicalPower = true;
    public static int pullGroupingWindowMs = 220;
    public static double minPullDamage = 1_000_000.0;
    public static boolean etherwarpPreLookEnabled = true;
    public static double etherwarpSafetyMargin = 1.5;
    public static double etherwarpMaxRange = 61.0;
    public static int etherwarpSearchRadius = 18;
    public static String kuudraPreSpot = "AUTO";
    public static boolean lastBreathTrackerEnabled = true;
    public static boolean lbHideAfterBuild = false;
    public static int lbHudX = 12;
    public static int lbHudY = 140;
    public static double lbHudScale = 1.0;

    private SudConfig() {}

    public static void load() {
        if (!Files.exists(CONFIG_PATH)) {
            save();
            return;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(CONFIG_PATH)) {
            props.load(in);
            hudX = parseInt(props.getProperty("hudX"), 12);
            hudY = parseInt(props.getProperty("hudY"), 48);
            hudScale = parseScale(props.getProperty("hudScale"), 1.0);
            autoUpdateFromReleases = Boolean.parseBoolean(
                    props.getProperty("autoUpdateFromReleases", "false"));
            githubToken = props.getProperty("githubToken", "").trim();
            githubRepoOwner = props.getProperty("githubRepoOwner", "tsudowo").trim();
            githubRepoName = props.getProperty("githubRepoName", "SudAddons").trim();
            String configuredCosmeticsUrl = props.getProperty("cosmeticsRawUrl", DEFAULT_COSMETICS_URL).trim();
            if (configuredCosmeticsUrl.isBlank() || configuredCosmeticsUrl.equals(LEGACY_COSMETICS_URL)) {
                cosmeticsRawUrl = DEFAULT_COSMETICS_URL;
            } else {
                cosmeticsRawUrl = configuredCosmeticsUrl;
            }
            rendHelperEnabled = Boolean.parseBoolean(props.getProperty("rendHelperEnabled", "true"));
            hudEnabled = Boolean.parseBoolean(props.getProperty("hudEnabled", "true"));
            devDummyMode = Boolean.parseBoolean(props.getProperty("devDummyMode", "false"));
            debugChat = Boolean.parseBoolean(props.getProperty("debugChat", "false"));
            hypixelApiKey = props.getProperty("hypixelApiKey", "").trim();
            statsDebugMode = Boolean.parseBoolean(props.getProperty("statsDebugMode", "false"));
            statsOnPartyJoin = Boolean.parseBoolean(props.getProperty("statsOnPartyJoin", "true"));
            sendStatsToParty = Boolean.parseBoolean(props.getProperty("sendStatsToParty", "true"));
            showCataLevel = Boolean.parseBoolean(props.getProperty("showCataLevel", "true"));
            showSPlusPb = Boolean.parseBoolean(props.getProperty("showSPlusPb", "true"));
            selectedDungeonFloor = parseDungeonFloor(props.getProperty("selectedDungeonFloor", "M7"));
            showSecrets = Boolean.parseBoolean(props.getProperty("showSecrets", "true"));
            showMagicalPower = Boolean.parseBoolean(props.getProperty("showMagicalPower", "true"));
            pullGroupingWindowMs = Math.max(100, Math.min(1000,
                    parseInt(props.getProperty("pullGroupingWindowMs"), 220)));
            minPullDamage = Math.max(0.0,
                    parseNonNegativeDouble(props.getProperty("minPullDamage"), 1_000_000.0));
            etherwarpPreLookEnabled = Boolean.parseBoolean(
                    props.getProperty("etherwarpPreLookEnabled", "true"));
            etherwarpSafetyMargin = Math.max(0.0, Math.min(15.0,
                    parseNonNegativeDouble(props.getProperty("etherwarpSafetyMargin"), 1.5)));
            etherwarpMaxRange = Math.max(1.0, Math.min(128.0,
                    parsePositiveDouble(props.getProperty("etherwarpMaxRange"), 61.0)));
            etherwarpSearchRadius = Math.max(1, Math.min(32,
                    parseInt(props.getProperty("etherwarpSearchRadius"), 18)));
            kuudraPreSpot = props.getProperty("kuudraPreSpot", "AUTO").trim();
            if (kuudraPreSpot.isBlank()) kuudraPreSpot = "AUTO";
            lastBreathTrackerEnabled = Boolean.parseBoolean(
                    props.getProperty("lastBreathTrackerEnabled", "true"));
            lbHideAfterBuild = Boolean.parseBoolean(
                    props.getProperty("lbHideAfterBuild", "false"));
            lbHudX = parseInt(props.getProperty("lbHudX"), 12);
            lbHudY = parseInt(props.getProperty("lbHudY"), 140);
            lbHudScale = parseScale(props.getProperty("lbHudScale"), 1.0);
        } catch (IOException ignored) {
        }
    }

    public static void save() {
        Properties props = new Properties();
        props.setProperty("hudX", String.valueOf(hudX));
        props.setProperty("hudY", String.valueOf(hudY));
        props.setProperty("hudScale", String.valueOf(hudScale));
        props.setProperty("autoUpdateFromReleases", String.valueOf(autoUpdateFromReleases));
        props.setProperty("githubToken", githubToken == null ? "" : githubToken);
        props.setProperty("githubRepoOwner", githubRepoOwner == null ? "tsudowo" : githubRepoOwner);
        props.setProperty("githubRepoName", githubRepoName == null ? "SudAddons" : githubRepoName);
        props.setProperty("cosmeticsRawUrl", cosmeticsRawUrl == null ? DEFAULT_COSMETICS_URL : cosmeticsRawUrl);
        props.setProperty("rendHelperEnabled", String.valueOf(rendHelperEnabled));
        props.setProperty("hudEnabled", String.valueOf(hudEnabled));
        props.setProperty("devDummyMode", String.valueOf(devDummyMode));
        props.setProperty("debugChat", String.valueOf(debugChat));
        props.setProperty("hypixelApiKey", hypixelApiKey == null ? "" : hypixelApiKey);
        props.setProperty("statsDebugMode", String.valueOf(statsDebugMode));
        props.setProperty("statsOnPartyJoin", String.valueOf(statsOnPartyJoin));
        props.setProperty("sendStatsToParty", String.valueOf(sendStatsToParty));
        props.setProperty("showCataLevel", String.valueOf(showCataLevel));
        props.setProperty("showSPlusPb", String.valueOf(showSPlusPb));
        props.setProperty("selectedDungeonFloor", parseDungeonFloor(selectedDungeonFloor));
        props.setProperty("showSecrets", String.valueOf(showSecrets));
        props.setProperty("showMagicalPower", String.valueOf(showMagicalPower));
        props.setProperty("pullGroupingWindowMs", String.valueOf(pullGroupingWindowMs));
        props.setProperty("minPullDamage", String.valueOf(minPullDamage));
        props.setProperty("etherwarpPreLookEnabled", String.valueOf(etherwarpPreLookEnabled));
        props.setProperty("etherwarpSafetyMargin", String.valueOf(etherwarpSafetyMargin));
        props.setProperty("etherwarpMaxRange", String.valueOf(etherwarpMaxRange));
        props.setProperty("etherwarpSearchRadius", String.valueOf(etherwarpSearchRadius));
        props.setProperty("kuudraPreSpot", kuudraPreSpot == null || kuudraPreSpot.isBlank() ? "AUTO" : kuudraPreSpot);
        props.setProperty("lastBreathTrackerEnabled", String.valueOf(lastBreathTrackerEnabled));
        props.setProperty("lbHideAfterBuild", String.valueOf(lbHideAfterBuild));
        props.setProperty("lbHudX", String.valueOf(lbHudX));
        props.setProperty("lbHudY", String.valueOf(lbHudY));
        props.setProperty("lbHudScale", String.valueOf(lbHudScale));
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            try (OutputStream out = Files.newOutputStream(CONFIG_PATH)) {
                props.store(out, "SudAddons Config");
            }
        } catch (IOException ignored) {
        }
    }

    private static int parseInt(String val, int fallback) {
        if (val == null) return fallback;
        try {
            return Integer.parseInt(val.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String parseDungeonFloor(String floor) {
        if (floor == null) return "M7";
        return switch (floor.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "F7", "M4", "M5", "M6", "M7" -> floor.trim().toUpperCase(java.util.Locale.ROOT);
            default -> "M7";
        };
    }

    private static double parseScale(String val, double fallback) {
        if (val == null) return fallback;
        try {
            return clampHudScale(Double.parseDouble(val.trim()));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double parsePositiveDouble(String val, double fallback) {
        if (val == null) return fallback;
        try {
            double parsed = Double.parseDouble(val.trim());
            return Double.isFinite(parsed) && parsed > 0.0 ? parsed : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double parseNonNegativeDouble(String val, double fallback) {
        if (val == null) return fallback;
        try {
            double parsed = Double.parseDouble(val.trim());
            return Double.isFinite(parsed) && parsed >= 0.0 ? parsed : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static double clampHudScale(double scale) {
        if (!Double.isFinite(scale)) return 1.0;
        return Math.max(0.5, Math.min(2.0, scale));
    }
}
