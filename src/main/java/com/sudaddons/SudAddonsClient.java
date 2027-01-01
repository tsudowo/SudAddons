package com.sudaddons;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.sudaddons.config.SudConfig;
import com.sudaddons.cosmetics.CosmeticsManager;
import com.sudaddons.hud.HudEditScreen;
import com.sudaddons.hud.SudConfigScreen;
import com.sudaddons.hud.SudHudRenderer;
import com.sudaddons.kuudra.KuudraConstants;
import com.sudaddons.kuudra.KuudraEtherwarpRenderer;
import com.sudaddons.kuudra.KuudraEtherwarpSolver;
import com.sudaddons.kuudra.KuudraPhaseTracker;
import com.sudaddons.kuudra.KuudraTentacleTracker;
import com.sudaddons.kuudra.LastBreathTracker;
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
        KuudraEtherwarpRenderer.register();
        ReleaseUpdateChecker.checkForUpdates();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client ->
                ReleaseUpdateChecker.applyStagedUpdateOnClose());

        HudElementRegistry.attachElementAfter(
                VanillaHudElements.HOTBAR,
                Identifier.fromNamespaceAndPath("sudaddons", "rend_hud"),
                SudHudRenderer::renderHud
        );
        HudElementRegistry.attachElementAfter(
                VanillaHudElements.HOTBAR,
                Identifier.fromNamespaceAndPath("sudaddons", "last_breath_hud"),
                LastBreathTracker::renderHud
        );

        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) {
                KuudraPhaseTracker.onChatMessage(message);
                RendTracker.onChatMessage(message);
                DungeonStatsChecker.onIncomingGameChat(message);
                KuudraEtherwarpSolver.onChatMessage(message);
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
            KuudraPhaseTracker.tick(client);
            RendTracker.tick(client);
            LastBreathTracker.tick(client);
            KuudraTentacleTracker.tick(client);
            KuudraEtherwarpSolver.tick(client);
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
                                    "§6SudAddons§7: Dev Dummy Mode §cOFF §7(Kuudra mode)."));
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
                    .then(ClientCommands.literal("minpull")
                            .executes(ctx -> {
                                ctx.getSource().sendFeedback(Component.literal(
                                        "§6SudAddons§7: Minimum pull threshold is §f"
                                                + RendTracker.formatCompact(SudConfig.minPullDamage)
                                                + "§7. Use /sud minpull <value> (e.g. 1m, 5m, 500k, 0)."));
                                return 1;
                            })
                            .then(ClientCommands.argument("damage", StringArgumentType.word())
                                    .executes(ctx -> {
                                        String raw = StringArgumentType.getString(ctx, "damage");
                                        double parsed = RendTracker.parseDamageValue(raw);
                                        if (!Double.isFinite(parsed) || parsed < 0.0) {
                                            ctx.getSource().sendFeedback(Component.literal(
                                                    "§6SudAddons§7: §cInvalid threshold. Use a number like 1m, 5m, 500k, or 0."));
                                            return 0;
                                        }
                                        SudConfig.minPullDamage = parsed;
                                        SudConfig.save();
                                        ctx.getSource().sendFeedback(Component.literal(
                                                "§6SudAddons§7: Minimum pull threshold set to §f"
                                                        + RendTracker.formatCompact(SudConfig.minPullDamage) + "§7."));
                                        return 1;
                                    })))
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
                    .then(ClientCommands.literal("lb")
                            .executes(ctx -> {
                                SudConfig.lastBreathTrackerEnabled = !SudConfig.lastBreathTrackerEnabled;
                                SudConfig.save();
                                if (!SudConfig.lastBreathTrackerEnabled) {
                                    LastBreathTracker.reset();
                                }
                                ctx.getSource().sendFeedback(Component.literal(
                                        "§6SudAddons§7: Last Breath Tracker "
                                                + (SudConfig.lastBreathTrackerEnabled ? "§aON" : "§cOFF") + "§7."));
                                return 1;
                            })
                            .then(ClientCommands.literal("reset").executes(ctx -> {
                                LastBreathTracker.reset();
                                ctx.getSource().sendFeedback(Component.literal(
                                        "§6SudAddons§7: Last Breath counter reset."));
                                return 1;
                            }))
                            .then(ClientCommands.literal("hideafterbuild").executes(ctx -> {
                                SudConfig.lbHideAfterBuild = !SudConfig.lbHideAfterBuild;
                                SudConfig.save();
                                ctx.getSource().sendFeedback(Component.literal(
                                        "§6SudAddons§7: Hide Last Breath after Build "
                                                + (SudConfig.lbHideAfterBuild ? "§aON" : "§cOFF") + "§7."));
                                return 1;
                            }))
                            .then(ClientCommands.literal("pos")
                                    .then(ClientCommands.argument("x", IntegerArgumentType.integer(0))
                                            .then(ClientCommands.argument("y", IntegerArgumentType.integer(0))
                                                    .executes(ctx -> {
                                                        SudConfig.lbHudX = IntegerArgumentType.getInteger(ctx, "x");
                                                        SudConfig.lbHudY = IntegerArgumentType.getInteger(ctx, "y");
                                                        SudConfig.save();
                                                        ctx.getSource().sendFeedback(Component.literal(
                                                                "§6SudAddons§7: Last Breath HUD moved to ("
                                                                        + SudConfig.lbHudX + ", " + SudConfig.lbHudY + ")."));
                                                        return 1;
                                                    })))))
                    .then(ClientCommands.literal("etherwarp")
                            .executes(ctx -> {
                                SudConfig.etherwarpPreLookEnabled = !SudConfig.etherwarpPreLookEnabled;
                                SudConfig.save();
                                if (!SudConfig.etherwarpPreLookEnabled) {
                                    KuudraTentacleTracker.reset();
                                    KuudraEtherwarpSolver.reset();
                                }
                                ctx.getSource().sendFeedback(Component.literal(
                                        "§6SudAddons§7: Etherwarp Pre-Look "
                                                + (SudConfig.etherwarpPreLookEnabled ? "§aON" : "§cOFF") + "§7."));
                                return 1;
                            })
                            .then(ClientCommands.literal("margin")
                                    .then(ClientCommands.argument("blocks", DoubleArgumentType.doubleArg(0.0, 15.0))
                                            .executes(ctx -> {
                                                SudConfig.etherwarpSafetyMargin =
                                                        DoubleArgumentType.getDouble(ctx, "blocks");
                                                SudConfig.save();
                                                ctx.getSource().sendFeedback(Component.literal(
                                                        "§6SudAddons§7: Tentacle safety margin set to §f"
                                                                + SudConfig.etherwarpSafetyMargin + "§7."));
                                                return 1;
                                            })))
                            .then(ClientCommands.literal("range")
                                    .then(ClientCommands.argument("blocks", DoubleArgumentType.doubleArg(1.0, 128.0))
                                            .executes(ctx -> {
                                                SudConfig.etherwarpMaxRange =
                                                        DoubleArgumentType.getDouble(ctx, "blocks");
                                                SudConfig.save();
                                                ctx.getSource().sendFeedback(Component.literal(
                                                        "§6SudAddons§7: Etherwarp max range set to §f"
                                                                + SudConfig.etherwarpMaxRange + "§7."));
                                                return 1;
                                            })))
                            .then(ClientCommands.literal("spot")
                                    .then(ClientCommands.argument("name", StringArgumentType.word())
                                            .executes(ctx -> {
                                                String raw = StringArgumentType.getString(ctx, "name");
                                                if ("auto".equalsIgnoreCase(raw)) {
                                                    SudConfig.kuudraPreSpot = "AUTO";
                                                } else {
                                                    KuudraConstants.SupplySpot spot =
                                                            KuudraConstants.SupplySpot.parse(raw);
                                                    if (spot == null) {
                                                        ctx.getSource().sendFeedback(Component.literal(
                                                                "§6SudAddons§7: §cUnknown spot. Use auto, triangle, x, equals, slash, shop, xcannon, or square."));
                                                        return 0;
                                                    }
                                                    SudConfig.kuudraPreSpot = spot.name();
                                                }
                                                SudConfig.save();
                                                KuudraEtherwarpSolver.reset();
                                                ctx.getSource().sendFeedback(Component.literal(
                                                        "§6SudAddons§7: Kuudra pre-spot set to §f"
                                                                + SudConfig.kuudraPreSpot + "§7."));
                                                return 1;
                                            })))
                            .then(ClientCommands.literal("phase")
                                    .then(ClientCommands.argument("phase", StringArgumentType.word())
                                            .executes(ctx -> {
                                                String raw = StringArgumentType.getString(ctx, "phase")
                                                        .trim().toLowerCase(java.util.Locale.ROOT);
                                                switch (raw) {
                                                    case "supplies" -> KuudraPhaseTracker.setManualPhase(
                                                            KuudraPhaseTracker.Phase.SUPPLIES);
                                                    case "kill" -> KuudraPhaseTracker.setManualPhase(
                                                            KuudraPhaseTracker.Phase.KILL);
                                                    case "idle", "off" -> KuudraPhaseTracker.clearManualOverride();
                                                    default -> {
                                                        ctx.getSource().sendFeedback(Component.literal(
                                                                "§6SudAddons§7: §cUse supplies, kill, or idle."));
                                                        return 0;
                                                    }
                                                }
                                                ctx.getSource().sendFeedback(Component.literal(
                                                        "§6SudAddons§7: Kuudra phase set to §f"
                                                                + KuudraPhaseTracker.phase() + "§7."));
                                                return 1;
                                            })))
                            .then(ClientCommands.literal("status").executes(ctx -> {
                                KuudraTentacleTracker.TentacleSnapshot snap = KuudraTentacleTracker.snapshot();
                                KuudraEtherwarpSolver.StatusSnapshot status =
                                        KuudraEtherwarpSolver.getStatusSnapshot();
                                String spotText = status.spot() == null
                                        ? "none"
                                        : status.spot().name();
                                String preSpotText = status.assignedPreSpot() == null
                                        ? "none"
                                        : status.assignedPreSpot().name();
                                String missingText = status.missingSpots().isEmpty()
                                        ? "none"
                                        : status.missingSpots().toString();
                                String destinationText = status.destinationBlock() == null
                                        ? "none"
                                        : status.destinationBlock().toShortString();
                                String resolvedText = status.resolvedBlock() == null
                                        ? "none"
                                        : status.resolvedBlock().toShortString();
                                ctx.getSource().sendFeedback(Component.literal(
                                        "§6SudAddons§7: mode=§f" + status.mode()
                                                + "§7, reason=§f" + status.reason()
                                                + "§7, trackerState=§f" + KuudraPhaseTracker.trackerState()
                                                + "§7, assignedPre=§f" + preSpotText
                                                + "§7, missing=§f" + missingText
                                                + "§7, spot=§f" + spotText
                                                + "§7, targetSource=§f" + status.targetSource()
                                                + "§7, resolvedBlock=§f" + resolvedText
                                                + "§7, activeTentacles=§f" + snap.centers().size()
                                                + "\n§6SudAddons§7: destinationBlock=§f" + destinationText
                                                + "§7, latchedPearlLanding=§f("
                                                + KuudraEtherwarpSolver.fmt(status.latchedPearlLanding()) + ")"
                                                + "§7, actualLanding=§f("
                                                + KuudraEtherwarpSolver.fmt(status.actualLanding()) + ")"
                                                + "§7, delta=§f("
                                                + KuudraEtherwarpSolver.fmt(status.delta()) + ")"));
                                return 1;
                            })))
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
