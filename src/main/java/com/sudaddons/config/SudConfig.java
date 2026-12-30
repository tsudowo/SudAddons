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

    public static int hudX = 12;
    public static int hudY = 48;
    public static double hudScale = 1.0;
    public static boolean autoUpdateFromReleases = false;
    public static String githubToken = "";
    public static String githubRepoOwner = "tsudowo";
    public static String githubRepoName = "SudAddons";
    public static String cosmeticsRawUrl =
            "https://raw.githubusercontent.com/tsudowo/SudAddons/master/cosmetics.json";
    public static boolean rendHelperEnabled = true;
    public static boolean hudEnabled = true;
    public static boolean devDummyMode = false;
    public static boolean debugChat = false;
    public static double pullBackboneRatio = 0.5;
    public static double backboneFinalDamageRatio = 0.5;
    public static int pullGroupingWindowMs = 350;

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
            cosmeticsRawUrl = props.getProperty("cosmeticsRawUrl",
                    "https://raw.githubusercontent.com/tsudowo/SudAddons/master/cosmetics.json").trim();
            if (cosmeticsRawUrl.isBlank()) {
                cosmeticsRawUrl = "https://raw.githubusercontent.com/tsudowo/SudAddons/master/cosmetics.json";
            }
            rendHelperEnabled = Boolean.parseBoolean(props.getProperty("rendHelperEnabled", "true"));
            hudEnabled = Boolean.parseBoolean(props.getProperty("hudEnabled", "true"));
            devDummyMode = Boolean.parseBoolean(props.getProperty("devDummyMode", "false"));
            debugChat = Boolean.parseBoolean(props.getProperty("debugChat", "false"));
            pullBackboneRatio = parsePositiveDouble(props.getProperty("pullBackboneRatio"), 0.5);
            backboneFinalDamageRatio = parsePositiveDouble(
                    props.getProperty("backboneFinalDamageRatio"), 0.5);
            pullGroupingWindowMs = Math.max(100, Math.min(1000,
                    parseInt(props.getProperty("pullGroupingWindowMs"), 350)));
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
        props.setProperty("cosmeticsRawUrl", cosmeticsRawUrl == null
                ? "https://raw.githubusercontent.com/tsudowo/SudAddons/master/cosmetics.json"
                : cosmeticsRawUrl);
        props.setProperty("rendHelperEnabled", String.valueOf(rendHelperEnabled));
        props.setProperty("hudEnabled", String.valueOf(hudEnabled));
        props.setProperty("devDummyMode", String.valueOf(devDummyMode));
        props.setProperty("debugChat", String.valueOf(debugChat));
        props.setProperty("pullBackboneRatio", String.valueOf(pullBackboneRatio));
        props.setProperty("backboneFinalDamageRatio", String.valueOf(backboneFinalDamageRatio));
        props.setProperty("pullGroupingWindowMs", String.valueOf(pullGroupingWindowMs));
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

    public static double clampHudScale(double scale) {
        if (!Double.isFinite(scale)) return 1.0;
        return Math.max(0.5, Math.min(2.0, scale));
    }
}
