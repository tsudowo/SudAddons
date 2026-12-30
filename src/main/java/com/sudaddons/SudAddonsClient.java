package com.sudaddons;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.sudaddons.config.SudConfig;
import com.sudaddons.cosmetics.CosmeticsManager;
import com.sudaddons.hud.HudEditScreen;
import com.sudaddons.hud.SudConfigScreen;
import com.sudaddons.hud.SudHudRenderer;
import com.sudaddons.rend.RendTracker;
import com.sudaddons.stats.DungeonStatsChecker;
import com.sudaddons.updater.ReleaseUpdateChecker;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

public class SudAddonsClient implements ClientModInitializer {
    private static boolean openConfigScreenNextTick = false;
    private static boolean openHudEditorNextTick = false;

    @Override
    public void onInitializeClient() {
        SudConfig.load();
        CosmeticsManager.initialize();
        ReleaseUpdateChecker.checkForUpdates();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client ->
                ReleaseUpdateChecker.applyStagedUpdateOnClose());

        HudElementRegistry.attachElementAfter(
                VanillaHudElements.HOTBAR,
                Identifier.fromNamespaceAndPath("sudaddons", "rend_hud"),
                SudHudRenderer::renderHud
        );

        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) {
                RendTracker.onChatMessage(message);
                DungeonStatsChecker.onIncomingGameChat(message);
            }
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (openConfigScreenNextTick) {
                openConfigScreenNextTick = false;
                client.gui.setScreen(new SudConfigScreen());
            } else if (openHudEditorNextTick) {
                openHudEditorNextTick = false;
                client.gui.setScreen(new HudEditScreen());
            }
            RendTracker.tick(client);
            ReleaseUpdateChecker.showPendingNotice(client);
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) -> {
            dispatcher.register(ClientCommands.literal("sud")
                    .executes(ctx -> {
                        openConfigScreenNextTick = true;
                        return 1;
                    })
                    .then(ClientCommands.literal("dev").executes(ctx -> {
                        SudConfig.devDummyMode = !SudConfig.devDummyMode;
                        SudConfig.save();
                        if (SudConfig.devDummyMode) {
                            RendTracker.startSession("Dev Dummy Mode");
                            ctx.getSource().sendFeedback(Component.literal(
                                    SudConfig.rendHelperEnabled
                                            ? "§6SudAddons§7: Dev Dummy Mode §aON §7(tracking nearest Training Dummy)."
                                            : "§6SudAddons§7: Dev Dummy Mode §aON §7(Rend Helper is disabled)."));
                        } else {
                            RendTracker.stopSessionWithSummary();
                            ctx.getSource().sendFeedback(Component.literal(
                                    "§6SudAddons§7: Dev Dummy Mode §cOFF §7(Kuudra Phase 4 mode)."));
                        }
                        return 1;
                    }))
                    .then(ClientCommands.literal("start").executes(ctx -> {
                        if (!SudConfig.rendHelperEnabled) {
                            ctx.getSource().sendFeedback(Component.literal(
                                    "§6SudAddons§7: Rend Helper is disabled. Enable it from /sud."));
                            return 0;
                        }
                        RendTracker.startSession("Manual");
                        ctx.getSource().sendFeedback(Component.literal("§6SudAddons§7: Tracker started / reset."));
                        return 1;
                    }))
                    .then(ClientCommands.literal("reset").executes(ctx -> {
                        RendTracker.stopSession();
                        ctx.getSource().sendFeedback(Component.literal("§6SudAddons§7: Tracker stopped and cleared."));
                        return 1;
                    }))
                    .then(ClientCommands.literal("update").executes(ctx -> {
                        boolean started = ReleaseUpdateChecker.checkForUpdatesManually();
                        ctx.getSource().sendFeedback(Component.literal(started
                                ? "§6SudAddons§7: Checking GitHub for updates..."
                                : "§6SudAddons§7: An update check is already in progress."));
                        return started ? 1 : 0;
                    }))
                    .then(ClientCommands.literal("cosmetics")
                            .then(ClientCommands.literal("refresh").executes(ctx -> {
                                CosmeticsManager.RefreshResult result = CosmeticsManager.refreshManually();
                                String message = switch (result) {
                                    case STARTED -> "§6SudAddons§7: Refreshing player cosmetics...";
                                    case IN_PROGRESS -> "§6SudAddons§7: A cosmetics refresh is already in progress.";
                                    case COOLDOWN -> "§6SudAddons§7: Manual cosmetics refresh is on cooldown.";
                                };
                                ctx.getSource().sendFeedback(Component.literal(message));
                                return result == CosmeticsManager.RefreshResult.STARTED ? 1 : 0;
                            })))
                    .then(ClientCommands.literal("hud").executes(ctx -> {
                        openHudEditorNextTick = true;
                        return 1;
                    }))
                    .then(ClientCommands.literal("pos")
                            .then(ClientCommands.argument("x", IntegerArgumentType.integer(0))
                                    .then(ClientCommands.argument("y", IntegerArgumentType.integer(0))
                                            .executes(ctx -> {
                                                SudConfig.hudX = IntegerArgumentType.getInteger(ctx, "x");
                                                SudConfig.hudY = IntegerArgumentType.getInteger(ctx, "y");
                                                SudConfig.save();
                                                ctx.getSource().sendFeedback(Component.literal(
                                                        "§6SudAddons§7: HUD moved to (" + SudConfig.hudX + ", " + SudConfig.hudY + ")."));
                                                return 1;
                                            }))))
                    .then(ClientCommands.literal("debug").executes(ctx -> {
                        SudConfig.debugChat = !SudConfig.debugChat;
                        SudConfig.save();
                        ctx.getSource().sendFeedback(Component.literal(
                                "§6SudAddons§7: Debug chat " + (SudConfig.debugChat ? "§aON" : "§cOFF") + "§7."));
                        return 1;
                    })));
            dispatcher.register(ClientCommands.literal("dungeonstats")
                    .executes(ctx -> {
                        ctx.getSource().sendFeedback(Component.literal(
                                "§6[SudAddons] §cUsage: /dungeonstats <playerName>"));
                        return 0;
                    })
                    .then(ClientCommands.argument("playerName", StringArgumentType.word())
                            .executes(ctx -> {
                                DungeonStatsChecker.fetchStats(
                                        StringArgumentType.getString(ctx, "playerName"), true, false);
                                return 1;
                            })));
            dispatcher.register(ClientCommands.literal("ds")
                    .executes(ctx -> {
                        ctx.getSource().sendFeedback(Component.literal(
                                "§6[SudAddons] §cUsage: /dungeonstats <playerName>"));
                        return 0;
                    })
                    .then(ClientCommands.argument("playerName", StringArgumentType.word())
                            .executes(ctx -> {
                                DungeonStatsChecker.fetchStats(
                                        StringArgumentType.getString(ctx, "playerName"), true, false);
                                return 1;
                            })));
            dispatcher.register(ClientCommands.literal("powertest")
                    .executes(ctx -> {
                        ctx.getSource().sendFeedback(Component.literal(
                                "§6[SudAddons] §cUsage: /powertest <playerName>"));
                        return 0;
                    })
                    .then(ClientCommands.argument("playerName", StringArgumentType.word())
                            .executes(ctx -> {
                                DungeonStatsChecker.fetchPowerTest(
                                        StringArgumentType.getString(ctx, "playerName"), false);
                                return 1;
                            })));
            dispatcher.register(ClientCommands.literal("ptest")
                    .executes(ctx -> {
                        ctx.getSource().sendFeedback(Component.literal(
                                "§6[SudAddons] §cUsage: /powertest <playerName>"));
                        return 0;
                    })
                    .then(ClientCommands.argument("playerName", StringArgumentType.word())
                            .executes(ctx -> {
                                DungeonStatsChecker.fetchPowerTest(
                                        StringArgumentType.getString(ctx, "playerName"), false);
                                return 1;
                            })));
        });
    }
}
