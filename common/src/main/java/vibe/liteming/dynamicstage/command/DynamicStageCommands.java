package vibe.liteming.dynamicstage.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import vibe.liteming.dynamicstage.flight.StageFlightAssets;
import vibe.liteming.dynamicstage.config.StageServerConfig;
import vibe.liteming.dynamicstage.lod.LodDistributionStore;
import vibe.liteming.dynamicstage.lod.LodPackageOffer;
import vibe.liteming.dynamicstage.network.DynamicStageNetwork;
import vibe.liteming.dynamicstage.stage.StageSession;
import vibe.liteming.dynamicstage.stage.StageBoundary;
import vibe.liteming.dynamicstage.stage.StageClientScene;
import vibe.liteming.dynamicstage.stage.StageSessionManager;
import vibe.liteming.dynamicstage.template.StageTemplate;
import vibe.liteming.dynamicstage.template.StageTemplateStore;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class DynamicStageCommands {

    private DynamicStageCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(buildRoot("dstage"));
        // Keep the long name as a compatibility alias for existing scripts.
        dispatcher.register(buildRoot("dynamicstage"));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> buildRoot(String name) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal(name);
        root.then(Commands.literal("start").requires(source -> source.hasPermission(2))
                        .then(Commands.argument("stage", StringArgumentType.string())
                                .then(Commands.argument("lod_pack", ResourceLocationArgument.id())
                                        .then(Commands.argument("x", IntegerArgumentType.integer())
                                                .then(Commands.argument("y", IntegerArgumentType.integer())
                                                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                                                .executes(ctx -> start(ctx.getSource(),
                                                                        StringArgumentType.getString(ctx, "stage"),
                                                                        ResourceLocationArgument.getId(ctx, "lod_pack"),
                                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                                        IntegerArgumentType.getInteger(ctx, "y"),
                                                                        IntegerArgumentType.getInteger(ctx, "z"), 1))
                                                                .then(Commands.argument("capacity", IntegerArgumentType.integer(1,
                                                                                StageSession.MAX_CAPACITY))
                                                                        .executes(ctx -> start(ctx.getSource(),
                                                                                StringArgumentType.getString(ctx, "stage"),
                                                                                ResourceLocationArgument.getId(ctx, "lod_pack"),
                                                                                IntegerArgumentType.getInteger(ctx, "x"),
                                                                                IntegerArgumentType.getInteger(ctx, "y"),
                                                                                IntegerArgumentType.getInteger(ctx, "z"),
                                                                                IntegerArgumentType.getInteger(ctx, "capacity"))))))))));
        root.then(Commands.literal("join")
                .then(Commands.argument("instance", StringArgumentType.string())
                        .suggests(DynamicStageCommands::suggestJoinableInstances)
                                .executes(ctx -> join(ctx.getSource(), StringArgumentType.getString(ctx, "instance")))));
        root.then(Commands.literal("invite")
                .then(Commands.literal("accept")
                        .then(Commands.argument("token", StringArgumentType.word())
                                .executes(ctx -> acceptInvite(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "token")))))
                .then(Commands.argument("player", EntityArgument.player())
                        .executes(ctx -> invite(ctx.getSource(), EntityArgument.getPlayer(ctx, "player")))));
        LiteralArgumentBuilder<CommandSourceStack> templates = Commands.literal("template")
                .requires(source -> source.hasPermission(2));
        templates.then(Commands.literal("list").executes(ctx -> templateList(ctx.getSource())));
        templates.then(Commands.literal("reset").executes(ctx -> templateReset(ctx.getSource())));
        templates.then(Commands.literal("start")
                .then(Commands.argument("template", StringArgumentType.word())
                        .suggests(DynamicStageCommands::suggestTemplates)
                        .executes(ctx -> templateStart(ctx.getSource(),
                                StringArgumentType.getString(ctx, "template")))));
        templates.then(Commands.literal("delete")
                .then(Commands.argument("template", StringArgumentType.word())
                        .suggests(DynamicStageCommands::suggestLocalTemplates)
                        .executes(ctx -> templateDelete(ctx.getSource(),
                                StringArgumentType.getString(ctx, "template")))));
        RequiredArgumentBuilder<CommandSourceStack, String> lifecyclePolicy =
                Commands.argument("lifecycle", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                java.util.List.of("release", "retain"), builder));
        lifecyclePolicy.executes(ctx -> templateSave(ctx.getSource(),
                StringArgumentType.getString(ctx, "template"),
                parseInstanceMode(StringArgumentType.getString(ctx, "instance_mode")),
                parseLifecyclePolicy(StringArgumentType.getString(ctx, "lifecycle")),
                StageTemplate.CleanupPolicy.FULL, StageTemplate.InteractionPolicy.ADVENTURE));
        RequiredArgumentBuilder<CommandSourceStack, String> cleanupPolicy =
                Commands.argument("cleanup", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                java.util.List.of("full", "overlay"), builder));
        cleanupPolicy.executes(ctx -> templateSave(ctx.getSource(),
                StringArgumentType.getString(ctx, "template"),
                parseInstanceMode(StringArgumentType.getString(ctx, "instance_mode")),
                parseLifecyclePolicy(StringArgumentType.getString(ctx, "lifecycle")),
                parseCleanupPolicy(StringArgumentType.getString(ctx, "cleanup")),
                StageTemplate.InteractionPolicy.ADVENTURE));
        RequiredArgumentBuilder<CommandSourceStack, String> interactionPolicy =
                Commands.argument("interaction", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                java.util.List.of("adventure", "locked"), builder));
        interactionPolicy.executes(ctx -> templateSave(ctx.getSource(),
                StringArgumentType.getString(ctx, "template"),
                parseInstanceMode(StringArgumentType.getString(ctx, "instance_mode")),
                parseLifecyclePolicy(StringArgumentType.getString(ctx, "lifecycle")),
                parseCleanupPolicy(StringArgumentType.getString(ctx, "cleanup")),
                parseInteractionPolicy(StringArgumentType.getString(ctx, "interaction"))));
        cleanupPolicy.then(interactionPolicy);
        lifecyclePolicy.then(cleanupPolicy);
        RequiredArgumentBuilder<CommandSourceStack, String> instanceMode =
                Commands.argument("instance_mode", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                java.util.List.of("parallel", "shared"), builder));
        instanceMode.executes(ctx -> templateSave(ctx.getSource(),
                StringArgumentType.getString(ctx, "template"),
                parseInstanceMode(StringArgumentType.getString(ctx, "instance_mode")),
                StageTemplate.LifecyclePolicy.RELEASE_WHEN_EMPTY, StageTemplate.CleanupPolicy.FULL,
                StageTemplate.InteractionPolicy.ADVENTURE));
        instanceMode.then(lifecyclePolicy);
        RequiredArgumentBuilder<CommandSourceStack, String> templateName =
                Commands.argument("template", StringArgumentType.word());
        templateName.executes(ctx -> templateSave(ctx.getSource(),
                StringArgumentType.getString(ctx, "template"), StageTemplate.InstanceMode.PARALLEL,
                StageTemplate.LifecyclePolicy.RELEASE_WHEN_EMPTY, StageTemplate.CleanupPolicy.FULL,
                StageTemplate.InteractionPolicy.ADVENTURE));
        templateName.then(instanceMode);
        templates.then(Commands.literal("save").then(templateName));
        templates.then(StageDirectorCommands.templateAnchorBranch());
        root.then(templates);
        RequiredArgumentBuilder<CommandSourceStack, Integer> anchorZ =
                Commands.argument("z", IntegerArgumentType.integer());
        anchorZ.executes(ctx -> anchor(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "x"),
                IntegerArgumentType.getInteger(ctx, "y"), IntegerArgumentType.getInteger(ctx, "z")));
        RequiredArgumentBuilder<CommandSourceStack, Integer> anchorY =
                Commands.argument("y", IntegerArgumentType.integer());
        anchorY.then(anchorZ);
        RequiredArgumentBuilder<CommandSourceStack, Integer> anchorX =
                Commands.argument("x", IntegerArgumentType.integer());
        anchorX.then(anchorY);
        root.then(Commands.literal("anchor").requires(source -> source.hasPermission(2)).then(anchorX));
        root.then(Commands.literal("backdrop").requires(source -> source.hasPermission(2))
                .then(Commands.literal("status").executes(ctx -> backdropStatus(ctx.getSource())))
                .then(Commands.literal("follow")
                        .then(Commands.literal("on").executes(ctx -> followPlayer(ctx.getSource(), true)))
                        .then(Commands.literal("off").executes(ctx -> followPlayer(ctx.getSource(), false))))
                .then(Commands.literal("movement")
                        .then(Commands.argument("scale", DoubleArgumentType.doubleArg(
                                        StageClientScene.MIN_LOD_MOVEMENT_SCALE,
                                        StageClientScene.MAX_LOD_MOVEMENT_SCALE))
                                .executes(ctx -> movementScale(ctx.getSource(),
                                        (float) DoubleArgumentType.getDouble(ctx, "scale")))))
                .then(Commands.literal("dh-fade")
                        .then(Commands.argument("scale", DoubleArgumentType.doubleArg(
                                        StageClientScene.MIN_DH_NEAR_FADE_SCALE,
                                        StageClientScene.MAX_DH_NEAR_FADE_SCALE))
                                .executes(ctx -> dhNearFadeScale(ctx.getSource(),
                                        (float) DoubleArgumentType.getDouble(ctx, "scale")))))
                .then(Commands.literal("dh-clip")
                        .then(Commands.argument("scale", DoubleArgumentType.doubleArg(
                                        StageClientScene.MIN_DH_NEAR_CLIP_SCALE,
                                        StageClientScene.MAX_DH_NEAR_CLIP_SCALE))
                                .executes(ctx -> dhNearClipScale(ctx.getSource(),
                                        (float) DoubleArgumentType.getDouble(ctx, "scale")))))
                .then(Commands.literal("voxy-near")
                        .then(Commands.argument("distance", DoubleArgumentType.doubleArg(
                                        StageClientScene.MIN_VOXY_NEAR_PLANE,
                                        StageClientScene.MAX_VOXY_NEAR_PLANE))
                                .executes(ctx -> voxyNearPlane(ctx.getSource(),
                                        (float) DoubleArgumentType.getDouble(ctx, "distance")))))
                .then(Commands.literal("voxy-culling")
                        .then(Commands.argument("enabled", BoolArgumentType.bool())
                                .executes(ctx -> voxyNearCulling(ctx.getSource(),
                                        BoolArgumentType.getBool(ctx, "enabled")))))
                .then(backdropSwitchCommand())
                .then(backdropVisibility("show", true))
                .then(backdropVisibility("hide", false))
                .then(Commands.literal("blur")
                        .then(Commands.argument("radius", IntegerArgumentType.integer(
                                        0, (int) StageClientScene.MAX_BLUR_RADIUS))
                                .executes(ctx -> backdropBlur(ctx.getSource(),
                                        IntegerArgumentType.getInteger(ctx, "radius"))))));
        LiteralArgumentBuilder<CommandSourceStack> time = Commands.literal("time")
                .requires(source -> source.hasPermission(2));
        time.then(Commands.literal("status").executes(ctx -> timeStatus(ctx.getSource())));
        time.then(Commands.literal("follow").executes(ctx -> timeFollow(ctx.getSource())));
        time.then(Commands.literal("fixed")
                .then(Commands.argument("day_time", IntegerArgumentType.integer(0, 23_999))
                        .executes(ctx -> timeFixed(ctx.getSource(),
                                IntegerArgumentType.getInteger(ctx, "day_time")))));
        RequiredArgumentBuilder<CommandSourceStack, Integer> cyclePeriod =
                Commands.argument("period_ticks", IntegerArgumentType.integer(
                        (int) StageClientScene.MIN_TIME_CYCLE_TICKS,
                        (int) StageClientScene.MAX_TIME_CYCLE_TICKS));
        cyclePeriod.executes(ctx -> timeCycle(ctx.getSource(),
                IntegerArgumentType.getInteger(ctx, "period_ticks"), null));
        cyclePeriod.then(Commands.argument("start_day_time", IntegerArgumentType.integer(0, 23_999))
                .executes(ctx -> timeCycle(ctx.getSource(),
                        IntegerArgumentType.getInteger(ctx, "period_ticks"),
                        IntegerArgumentType.getInteger(ctx, "start_day_time"))));
        time.then(Commands.literal("cycle").then(cyclePeriod));
        root.then(time);
        root.then(Commands.literal("exit").executes(ctx -> exit(ctx.getSource())));
        root.then(Commands.literal("sky").requires(source -> source.hasPermission(2))
                .then(Commands.literal("overworld").executes(ctx -> sky(ctx.getSource(),
                        StageClientScene.SkyMode.OVERWORLD)))
                .then(Commands.literal("end").executes(ctx -> sky(ctx.getSource(), StageClientScene.SkyMode.END)))
                .then(Commands.literal("off").executes(ctx -> sky(ctx.getSource(), StageClientScene.SkyMode.OFF))));
        LiteralArgumentBuilder<CommandSourceStack> boundary = Commands.literal("boundary")
                .requires(source -> source.hasPermission(2));
        boundary.then(Commands.literal("status").executes(ctx -> boundaryStatus(ctx.getSource())));
        boundary.then(Commands.literal("size")
                .then(Commands.argument("width", IntegerArgumentType.integer(
                                StageBoundary.MIN_HORIZONTAL_SIZE, StageBoundary.MAX_HORIZONTAL_SIZE))
                        .then(Commands.argument("depth", IntegerArgumentType.integer(
                                        StageBoundary.MIN_HORIZONTAL_SIZE, StageBoundary.MAX_HORIZONTAL_SIZE))
                                .then(Commands.argument("height", IntegerArgumentType.integer(
                                                StageBoundary.MIN_HEIGHT, StageBoundary.MAX_HEIGHT))
                                        .executes(ctx -> boundarySize(ctx.getSource(),
                                                IntegerArgumentType.getInteger(ctx, "width"),
                                                IntegerArgumentType.getInteger(ctx, "depth"),
                                                IntegerArgumentType.getInteger(ctx, "height")))))));
        boundary.then(Commands.literal("color")
                .then(Commands.argument("rgb", StringArgumentType.word())
                        .executes(ctx -> boundaryColor(ctx.getSource(),
                                StringArgumentType.getString(ctx, "rgb")))));
        root.then(boundary);
        LiteralArgumentBuilder<CommandSourceStack> flight = Commands.literal("flight")
                .requires(source -> source.hasPermission(2));
        flight.then(flightPlayCommand());
        flight.then(flightStopCommand());
        flight.then(StageDirectorCommands.flightPresetBranch());
        flight.then(StageDirectorCommands.flightPresetSaveBranch());
        RequiredArgumentBuilder<CommandSourceStack, String> flightScene =
                Commands.argument("scene", StringArgumentType.greedyString())
                        .suggests(DynamicStageCommands::suggestCMDCamScenes);
        flightScene.executes(ctx -> importCMDCamFlight(ctx.getSource(),
                StringArgumentType.getString(ctx, "stage"), StringArgumentType.getString(ctx, "scene")));
        flight.then(Commands.literal("import")
                .then(Commands.argument("stage", StringArgumentType.string()).then(flightScene)));
        flight.then(Commands.literal("importfile")
                .then(Commands.argument("stage", StringArgumentType.string())
                        .then(Commands.argument("file", StringArgumentType.greedyString())
                                .executes(ctx -> importCMDCamFileFlight(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "stage"),
                                        StringArgumentType.getString(ctx, "file"), null)))));
        flight.then(Commands.literal("importscene")
                .then(Commands.argument("stage", StringArgumentType.string())
                        .then(Commands.argument("file", StringArgumentType.string())
                                .then(Commands.argument("scene", StringArgumentType.greedyString())
                                        .executes(ctx -> importCMDCamFileFlight(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "stage"),
                                                StringArgumentType.getString(ctx, "file"),
                                                StringArgumentType.getString(ctx, "scene")))))));
        RequiredArgumentBuilder<CommandSourceStack, String> flightName =
                Commands.argument("name", StringArgumentType.word());
        flightName.suggests(DynamicStageCommands::suggestFlightImports);
        flightName.executes(ctx -> importJsonFlight(ctx.getSource(), StringArgumentType.getString(ctx, "stage"),
                StringArgumentType.getString(ctx, "name"), 1));
        flightName.then(Commands.argument("slot", IntegerArgumentType.integer(1, 10))
                .executes(ctx -> importJsonFlight(ctx.getSource(), StringArgumentType.getString(ctx, "stage"),
                        StringArgumentType.getString(ctx, "name"),
                        IntegerArgumentType.getInteger(ctx, "slot"))));
        flight.then(Commands.literal("importjson")
                .then(Commands.argument("stage", StringArgumentType.string()).then(flightName)));
        flight.then(Commands.literal("clear").then(Commands.argument("stage", StringArgumentType.string())
                .executes(ctx -> clearFlight(ctx.getSource(), StringArgumentType.getString(ctx, "stage")))));
        flight.then(Commands.literal("status").then(Commands.argument("stage", StringArgumentType.string())
                .executes(ctx -> flightStatus(ctx.getSource(), StringArgumentType.getString(ctx, "stage")))));
        RequiredArgumentBuilder<CommandSourceStack, String> libraryStage =
                Commands.argument("stage", StringArgumentType.string());
        libraryStage.executes(ctx -> useLibraryFlight(ctx.getSource(),
                StringArgumentType.getString(ctx, "stage"), StringArgumentType.getString(ctx, "stage")));
        libraryStage.then(Commands.argument("flight", StringArgumentType.word())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                        StageFlightAssets.listLibraryFlights(), builder))
                .executes(ctx -> useLibraryFlight(ctx.getSource(),
                        StringArgumentType.getString(ctx, "stage"),
                        StringArgumentType.getString(ctx, "flight"))));
        flight.then(Commands.literal("use").then(libraryStage));
        flight.then(Commands.literal("library").then(Commands.literal("list")
                .executes(ctx -> listLibraryFlights(ctx.getSource()))));
        root.then(flight);
        LiteralArgumentBuilder<CommandSourceStack> distribution = Commands.literal("distribution")
                .requires(source -> source.hasPermission(2));
        distribution.then(Commands.literal("list").executes(ctx -> distributionList(ctx.getSource())));
        distribution.then(Commands.literal("path").executes(ctx -> distributionPath(ctx.getSource())));
        distribution.then(Commands.literal("remove")
                .then(Commands.argument("lod_pack", ResourceLocationArgument.id())
                        .executes(ctx -> distributionRemove(ctx.getSource(),
                                ResourceLocationArgument.getId(ctx, "lod_pack")))));
        RequiredArgumentBuilder<CommandSourceStack, String> distributionUrl =
                Commands.argument("url", StringArgumentType.greedyString());
        distributionUrl.executes(ctx -> distributionSet(ctx.getSource(),
                ResourceLocationArgument.getId(ctx, "lod_pack"),
                StringArgumentType.getString(ctx, "delivery"),
                LongArgumentType.getLong(ctx, "bytes"),
                StringArgumentType.getString(ctx, "sha256"),
                StringArgumentType.getString(ctx, "url")));
        RequiredArgumentBuilder<CommandSourceStack, String> distributionHash =
                Commands.argument("sha256", StringArgumentType.word());
        distributionHash.then(distributionUrl);
        RequiredArgumentBuilder<CommandSourceStack, Long> distributionBytes =
                Commands.argument("bytes", LongArgumentType.longArg(1L, LodPackageOffer.MAX_BYTES));
        distributionBytes.then(distributionHash);
        RequiredArgumentBuilder<CommandSourceStack, String> distributionDelivery =
                Commands.argument("delivery", StringArgumentType.word())
                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                java.util.List.of("optional", "required"), builder));
        distributionDelivery.then(distributionBytes);
        distribution.then(Commands.literal("set")
                .then(Commands.argument("lod_pack", ResourceLocationArgument.id())
                        .then(distributionDelivery)));
        root.then(distribution);
        root.then(Commands.literal("reload").requires(source -> source.hasPermission(2))
                .executes(ctx -> reload(ctx.getSource())));
        root.then(Commands.literal("guide").requires(source -> source.hasPermission(2))
                .then(Commands.literal("on").executes(ctx -> setGuide(ctx.getSource(), true)))
                .then(Commands.literal("off").executes(ctx -> setGuide(ctx.getSource(), false)))
                .then(Commands.literal("status").executes(ctx -> guideStatus(ctx.getSource()))));
        root.then(StageDirectorCommands.directorBranch());
        return root;
    }

    private static int reload(CommandSourceStack source) {
        try {
            StageServerConfig.reload();
            StageTemplateStore.ReloadResult templates = StageTemplateStore.reload(source.getServer());
            LodDistributionStore.ReloadResult lods = LodDistributionStore.reload(source.getServer());
            StageFlightAssets.LibraryReloadResult flights = StageFlightAssets.reloadLibrary();
            for (String error : templates.errors()) {
                source.sendFailure(Component.literal("Template reload warning: " + error));
            }
            for (String error : lods.errors()) {
                source.sendFailure(Component.literal("LOD reload warning: " + error));
            }
            for (String error : flights.errors()) {
                source.sendFailure(Component.literal("Flight reload warning: " + error));
            }
            for (ServerPlayer player : source.getServer().getPlayerList().getPlayers()) {
                if (player.hasPermissions(2)) {
                    DynamicStageNetwork.sendTemplateList(player);
                }
            }
            int warnings = templates.errors().size() + lods.errors().size() + flights.errors().size();
            source.sendSuccess(() -> Component.literal("Reloaded Dynamic Stage resources: "
                    + templates.templates() + " templates (" + templates.migratedTemplates() + " converted), "
                    + lods.hostedPacks() + " server LOD packages (" + lods.generatedArchives()
                    + " archives generated), " + flights.flights() + " Flights, " + warnings + " warnings."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not reload Dynamic Stage resources: " + e.getMessage()));
            return 0;
        }
    }

    private static int distributionList(CommandSourceStack source) {
        try {
            var offers = LodDistributionStore.read(source.getServer());
            source.sendSuccess(() -> Component.literal(offers.isEmpty()
                    ? "No downloadable Dynamic Stage LOD packages are configured."
                    : "Downloadable Dynamic Stage LOD packages: " + String.join(", ", offers.keySet())), false);
            return offers.size();
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not read LOD distribution catalog: " + e.getMessage()));
            return 0;
        }
    }

    private static int distributionPath(CommandSourceStack source) {
        source.sendSuccess(() -> Component.literal("Dynamic Stage LOD distribution catalog: "
                + LodDistributionStore.path(source.getServer()) + "\nPortable server resource root: "
                + LodDistributionStore.serverResourceRoot() + "\nLegacy world archive root: "
                + LodDistributionStore.localArchiveRoot(source.getServer()) + "\nPortable template root: "
                + StageTemplateStore.rootDirectory()), false);
        return 1;
    }

    private static int distributionSet(CommandSourceStack source, ResourceLocation id, String rawDelivery,
                                       long bytes, String sha256, String url) {
        try {
            LodPackageOffer.Delivery delivery = LodPackageOffer.Delivery.valueOf(
                    rawDelivery.toUpperCase(java.util.Locale.ROOT));
            LodPackageOffer offer = new LodPackageOffer(delivery, url.trim(), bytes, sha256);
            LodDistributionStore.put(source.getServer(), id, offer);
            source.sendSuccess(() -> Component.literal("Published LOD package '" + id + "' as "
                    + delivery.name().toLowerCase(java.util.Locale.ROOT) + " (" + bytes + " bytes)."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not publish LOD package: " + e.getMessage()));
            return 0;
        }
    }

    private static int distributionRemove(CommandSourceStack source, ResourceLocation id) {
        try {
            if (!LodDistributionStore.remove(source.getServer(), id)) {
                source.sendFailure(Component.literal("LOD package '" + id + "' is not published."));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("Removed downloadable LOD package '" + id + "'."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not remove LOD package: " + e.getMessage()));
            return 0;
        }
    }

    private static int start(CommandSourceStack source, String stage, ResourceLocation pack,
                             int x, int y, int z, int capacity) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        if (!StageSessionManager.createAndEnter(player, stage, pack, new BlockPos(x, y, z), capacity)) {
            source.sendFailure(Component.literal("Could not prepare the stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stage preparation requested with LOD pack " + pack + '.'), true);
        return 1;
    }

    private static int join(CommandSourceStack source, String rawInstance) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        if (!StageSessionManager.join(player, rawInstance)) {
            return 0;
        }
        return 1;
    }

    private static CompletableFuture<Suggestions> suggestJoinableInstances(CommandContext<CommandSourceStack> context,
                                                                             SuggestionsBuilder builder) {
        if (context.getSource().getEntity() instanceof ServerPlayer player) {
            return SharedSuggestionProvider.suggest(StageSessionManager.visibleInstances(player).stream()
                    .filter(instance -> instance.available() && instance.members() < instance.capacity())
                    .map(StageSessionManager.InstanceSummary::label)
                    .map(StringArgumentType::escapeIfRequired), builder);
        }
        return builder.buildFuture();
    }

    private static int invite(CommandSourceStack source, ServerPlayer target) {
        if (!(source.getEntity() instanceof ServerPlayer inviter)
                || !StageSessionManager.invite(inviter, target)) {
            return 0;
        }
        return 1;
    }

    private static int acceptInvite(CommandSourceStack source, String rawToken) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        try {
            return StageSessionManager.acceptInvite(player, UUID.fromString(rawToken)) ? 1 : 0;
        } catch (IllegalArgumentException e) {
            source.sendFailure(Component.translatable("message.dynamicstage.invite.expired"));
            return 0;
        }
    }

    private static int setGuide(CommandSourceStack source, boolean enabled) {
        try {
            StageServerConfig.setGuideMessages(enabled);
            source.sendSuccess(() -> Component.translatable("message.dynamicstage.guide.setting",
                    guideValue(enabled)), true);
            return 1;
        } catch (IOException e) {
            source.sendFailure(Component.literal("Could not save Dynamic Stage server config: " + e.getMessage()));
            return 0;
        }
    }

    private static int guideStatus(CommandSourceStack source) {
        source.sendSuccess(() -> Component.translatable("message.dynamicstage.guide.status",
                guideValue(StageServerConfig.guideMessages())), false);
        return 1;
    }

    private static Component guideValue(boolean enabled) {
        return Component.translatable(enabled
                ? "message.dynamicstage.value.on" : "message.dynamicstage.value.off");
    }

    private static int templateSave(CommandSourceStack source, String id, StageTemplate.InstanceMode instanceMode,
                                     StageTemplate.LifecyclePolicy lifecyclePolicy,
                                     StageTemplate.CleanupPolicy cleanupPolicy,
                                     StageTemplate.InteractionPolicy interactionPolicy) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null) {
            source.sendFailure(Component.literal("Enter and configure a stage before saving it as a template."));
            return 0;
        }
        try {
            StageTemplate template = StageTemplateStore.capture(source.getServer(), session, id,
                    instanceMode, lifecyclePolicy, cleanupPolicy, interactionPolicy);
            StageTemplateStore.save(template);
            source.sendSuccess(() -> Component.literal("Saved portable stage template '" + id + "' ("
                    + instanceMode.name().toLowerCase(java.util.Locale.ROOT) + ", capacity "
                    + template.capacity() + ")."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not save stage template: " + e.getMessage()));
            return 0;
        }
    }

    private static int templateStart(CommandSourceStack source, String id) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        try {
            StageTemplate template = StageTemplateStore.load(source.getServer(), id);
            if (template == null) {
                source.sendFailure(Component.literal("Unknown stage template '" + id + "'."));
                return 0;
            }
            if (!StageSessionManager.createAndEnterTemplate(player, template)) {
                source.sendFailure(Component.literal("Could not prepare stage template '" + id + "'."));
                return 0;
            }
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not load stage template: " + e.getMessage()));
            return 0;
        }
    }

    private static int templateDelete(CommandSourceStack source, String id) {
        try {
            if (!StageTemplateStore.delete(id)) {
                if (StageTemplateStore.load(source.getServer(), id) != null) {
                    source.sendFailure(Component.literal("Stage template '" + id
                            + "' is supplied by a data pack and is read-only; remove its JSON source and reload the data pack."));
                    return 0;
                }
                source.sendFailure(Component.literal("Unknown stage template '" + id + "'."));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("Deleted stage template '" + id + "'."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not delete stage template: " + e.getMessage()));
            return 0;
        }
    }

    private static int templateReset(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        try {
            StageTemplate template = StageTemplateStore.load(source.getServer(), session.stageId());
            if (template == null || !StageSessionManager.resetTemplateArena(player, template)) {
                source.sendFailure(Component.literal("The active stage is not backed by a resettable template."));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("Reset the active arena from template '"
                    + template.id() + "'."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not reset stage template: " + e.getMessage()));
            return 0;
        }
    }

    private static int templateList(CommandSourceStack source) {
        try {
            java.util.List<String> ids = StageTemplateStore.list(source.getServer());
            source.sendSuccess(() -> Component.literal(ids.isEmpty()
                    ? "No portable stage templates are saved."
                    : "Stage templates: " + String.join(", ", ids)), false);
            return ids.size();
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not list stage templates: " + e.getMessage()));
            return 0;
        }
    }

    private static CompletableFuture<Suggestions> suggestTemplates(CommandContext<CommandSourceStack> context,
                                                                    SuggestionsBuilder builder) {
        try {
            return SharedSuggestionProvider.suggest(StageTemplateStore.list(context.getSource().getServer()), builder);
        } catch (IOException | RuntimeException e) {
            return builder.buildFuture();
        }
    }

    private static CompletableFuture<Suggestions> suggestLocalTemplates(CommandContext<CommandSourceStack> context,
                                                                         SuggestionsBuilder builder) {
        try {
            return SharedSuggestionProvider.suggest(StageTemplateStore.list(), builder);
        } catch (IOException | RuntimeException e) {
            return builder.buildFuture();
        }
    }

    private static StageTemplate.InstanceMode parseInstanceMode(String value) {
        return switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "shared" -> StageTemplate.InstanceMode.SHARED;
            case "parallel" -> StageTemplate.InstanceMode.PARALLEL;
            default -> throw new IllegalArgumentException("instance_mode must be shared or parallel");
        };
    }

    private static StageTemplate.LifecyclePolicy parseLifecyclePolicy(String value) {
        return switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "release", "on_create" -> StageTemplate.LifecyclePolicy.RELEASE_WHEN_EMPTY;
            case "retain", "manual" -> StageTemplate.LifecyclePolicy.RETAIN;
            default -> throw new IllegalArgumentException("lifecycle must be release or retain");
        };
    }

    private static StageTemplate.CleanupPolicy parseCleanupPolicy(String value) {
        return switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "full" -> StageTemplate.CleanupPolicy.FULL;
            case "overlay" -> StageTemplate.CleanupPolicy.OVERLAY;
            default -> throw new IllegalArgumentException("cleanup must be full or overlay");
        };
    }

    private static StageTemplate.InteractionPolicy parseInteractionPolicy(String value) {
        return switch (value.toLowerCase(java.util.Locale.ROOT)) {
            case "adventure" -> StageTemplate.InteractionPolicy.ADVENTURE;
            case "locked" -> StageTemplate.InteractionPolicy.LOCKED;
            default -> throw new IllegalArgumentException("interaction must be adventure or locked");
        };
    }

    private static int anchor(CommandSourceStack source, int x, int y, int z) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setAnchor(player, new BlockPos(x, y, z))) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Updated the instance LOD anchor."), true);
        return 1;
    }

    private static int followPlayer(CommandSourceStack source, boolean follow) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setFollowPlayer(player, follow)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("LOD player movement follow: "
                + (follow ? "on" : "off") + '.'), true);
        return 1;
    }

    private static int movementScale(CommandSourceStack source, float scale) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setLodMovementScale(player, scale)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("LOD player movement scale: " + scale + '.'), true);
        return 1;
    }

    private static int dhNearFadeScale(CommandSourceStack source, float scale) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setDhNearFadeScale(player, scale)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("DH near fade scale: " + scale + '.'), true);
        return 1;
    }

    private static int dhNearClipScale(CommandSourceStack source, float scale) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setDhNearClipScale(player, scale)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("DH near clip scale: " + scale + '.'), true);
        return 1;
    }

    private static int voxyNearPlane(CommandSourceStack source, float nearPlane) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setVoxyNearPlane(player, nearPlane)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Voxy near plane: " + nearPlane + '.'), true);
        return 1;
    }

    private static int voxyNearCulling(CommandSourceStack source, boolean enabled) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setVoxyNearCulling(player, enabled)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Voxy near-section culling: "
                + (enabled ? "enabled." : "disabled.")), true);
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> backdropVisibility(String name, boolean visible) {
        return Commands.literal(name)
                .executes(ctx -> backdropVisibility(ctx.getSource(), visible,
                        StageClientScene.Transition.INSTANT, 0))
                .then(Commands.literal("fade")
                        .then(Commands.argument("ticks", IntegerArgumentType.integer(
                                        1, StageClientScene.MAX_TRANSITION_TICKS))
                                .executes(ctx -> backdropVisibility(ctx.getSource(), visible,
                                        StageClientScene.Transition.FADE,
                                        IntegerArgumentType.getInteger(ctx, "ticks")))))
                .then(Commands.literal("blur")
                        .then(Commands.argument("ticks", IntegerArgumentType.integer(
                                        1, StageClientScene.MAX_TRANSITION_TICKS))
                                .executes(ctx -> backdropVisibility(ctx.getSource(), visible,
                                        StageClientScene.Transition.BLUR,
                                        IntegerArgumentType.getInteger(ctx, "ticks")))));
    }

    private static LiteralArgumentBuilder<CommandSourceStack> backdropSwitchCommand() {
        RequiredArgumentBuilder<CommandSourceStack, ResourceLocation> pack =
                Commands.argument("lod_pack", ResourceLocationArgument.id());
        pack.executes(ctx -> switchBackdrop(ctx.getSource(), ResourceLocationArgument.getId(ctx, "lod_pack"),
                StageClientScene.Transition.INSTANT, 0));
        pack.then(Commands.literal("fade")
                .then(Commands.argument("ticks", IntegerArgumentType.integer(
                                2, StageClientScene.MAX_TRANSITION_TICKS))
                        .executes(ctx -> switchBackdrop(ctx.getSource(),
                                ResourceLocationArgument.getId(ctx, "lod_pack"),
                                StageClientScene.Transition.FADE,
                                IntegerArgumentType.getInteger(ctx, "ticks")))));
        pack.then(Commands.literal("blur")
                .then(Commands.argument("ticks", IntegerArgumentType.integer(
                                2, StageClientScene.MAX_TRANSITION_TICKS))
                        .executes(ctx -> switchBackdrop(ctx.getSource(),
                                ResourceLocationArgument.getId(ctx, "lod_pack"),
                                StageClientScene.Transition.BLUR,
                                IntegerArgumentType.getInteger(ctx, "ticks")))));
        return Commands.literal("switch").then(pack);
    }

    private static int switchBackdrop(CommandSourceStack source, ResourceLocation lodPack,
                                      StageClientScene.Transition transition, int ticks) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.switchLodPack(player, lodPack, transition, ticks)) {
            source.sendFailure(Component.literal("Could not switch the active stage LOD package."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Switching the active stage LOD package to '"
                + lodPack + "'" + transitionSuffix(transition, ticks)), true);
        return 1;
    }

    private static int backdropVisibility(CommandSourceStack source, boolean visible,
                                            StageClientScene.Transition transition, int ticks) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setLodVisible(player, visible, transition, ticks)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stage LOD " + (visible ? "shown" : "hidden")
                + (transition == StageClientScene.Transition.INSTANT ? "."
                : " with " + transition.name().toLowerCase(java.util.Locale.ROOT)
                + " over " + ticks + " ticks.")), true);
        return 1;
    }

    private static int backdropBlur(CommandSourceStack source, int radius) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setLodBlur(player, radius)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stage LOD persistent blur radius: " + radius + '.'), true);
        return 1;
    }

    private static int backdropStatus(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        StageClientScene scene = session.clientScene();
        source.sendSuccess(() -> Component.literal("Stage backdrop: follow_player=" + scene.followPlayer()
                + ", movement_scale=" + scene.lodMovementScale()
                + ", dh_fade_scale=" + scene.dhNearFadeScale()
                + ", dh_clip_scale=" + scene.dhNearClipScale()
                + ", voxy_near_plane=" + scene.voxyNearPlane()
                + ", voxy_near_culling=" + scene.voxyNearCulling()
                + ", visible=" + scene.lodVisible() + ", blur=" + scene.lodBlurRadius()
                + ", transition=" + scene.lodTransition().name().toLowerCase(java.util.Locale.ROOT) + '.'), false);
        return 1;
    }

    private static LiteralArgumentBuilder<CommandSourceStack> flightPlayCommand() {
        RequiredArgumentBuilder<CommandSourceStack, String> specification =
                Commands.argument("flight", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> {
                            java.util.ArrayList<String> choices = new java.util.ArrayList<>();
                            choices.add("configured");
                            choices.add("configured fade ");
                            choices.add("configured blur ");
                            for (String name : StageFlightAssets.listLibraryFlights()) {
                                choices.add(name);
                                choices.add(name + " fade ");
                                choices.add(name + " blur ");
                            }
                            return SharedSuggestionProvider.suggest(choices, builder);
                        });
        specification.executes(ctx -> playFlight(ctx.getSource(),
                parseFlightPlay(StringArgumentType.getString(ctx, "flight"))));
        return Commands.literal("play").then(specification);
    }

    private static int playFlight(CommandSourceStack source, FlightPlaySpec specification) {
        if (specification == null) {
            source.sendFailure(Component.literal(
                    "Usage: /dstage flight play <flight> [fade|blur] [ticks]"));
            return 0;
        }
        return playFlight(source, specification.name(), specification.transition(), specification.ticks());
    }

    static FlightPlaySpec parseFlightPlay(String raw) {
        if (raw == null) {
            return null;
        }
        String[] parts = raw.trim().split("\\s+");
        if (parts.length == 1 && !parts[0].isBlank()) {
            return new FlightPlaySpec(parts[0], StageClientScene.Transition.INSTANT, 0);
        }
        if (parts.length != 3 || parts[0].isBlank()) {
            return null;
        }
        StageClientScene.Transition transition;
        if ("fade".equalsIgnoreCase(parts[1])) {
            transition = StageClientScene.Transition.FADE;
        } else if ("blur".equalsIgnoreCase(parts[1])) {
            transition = StageClientScene.Transition.BLUR;
        } else {
            return null;
        }
        try {
            int ticks = Integer.parseInt(parts[2]);
            if (ticks < 2 || ticks > StageClientScene.MAX_TRANSITION_TICKS) {
                return null;
            }
            return new FlightPlaySpec(parts[0], transition, ticks);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LiteralArgumentBuilder<CommandSourceStack> flightStopCommand() {
        return Commands.literal("stop")
                .executes(ctx -> stopFlight(ctx.getSource(), StageClientScene.Transition.INSTANT, 0))
                .then(Commands.literal("fade")
                        .then(Commands.argument("ticks", IntegerArgumentType.integer(
                                        2, StageClientScene.MAX_TRANSITION_TICKS))
                                .executes(ctx -> stopFlight(ctx.getSource(), StageClientScene.Transition.FADE,
                                        IntegerArgumentType.getInteger(ctx, "ticks")))))
                .then(Commands.literal("blur")
                        .then(Commands.argument("ticks", IntegerArgumentType.integer(
                                        2, StageClientScene.MAX_TRANSITION_TICKS))
                                .executes(ctx -> stopFlight(ctx.getSource(), StageClientScene.Transition.BLUR,
                                        IntegerArgumentType.getInteger(ctx, "ticks")))));
    }

    private static int playFlight(CommandSourceStack source, String name,
                                  StageClientScene.Transition transition, int ticks) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        Path worldRoot = source.getServer().getWorldPath(LevelResource.ROOT);
        try {
            StageFlightAssets.Asset asset = "configured".equals(name)
                    ? StageFlightAssets.findConfigured(worldRoot, session.stageId())
                    : StageFlightAssets.importFromLibrary(worldRoot, session.stageId(), name);
            if (asset == null) {
                source.sendFailure(Component.literal("No configured flight exists for '" + session.stageId() + "'."));
                return 0;
            }
            if (!StageSessionManager.setFlight(player, asset, transition, ticks)) {
                source.sendFailure(Component.literal("Could not change the active stage flight."));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("Playing stage flight '" + name + "'"
                    + transitionSuffix(transition, ticks)), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not play stage flight: " + e.getMessage()));
            return 0;
        }
    }

    private static int stopFlight(CommandSourceStack source, StageClientScene.Transition transition, int ticks) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.clearFlight(player, transition, ticks)) {
            source.sendFailure(Component.literal("Could not stop the active stage flight."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stopped the active stage flight"
                + transitionSuffix(transition, ticks)), true);
        return 1;
    }

    record FlightPlaySpec(String name, StageClientScene.Transition transition, int ticks) {
    }

    private static String transitionSuffix(StageClientScene.Transition transition, int ticks) {
        return transition == StageClientScene.Transition.INSTANT ? "."
                : " with " + transition.name().toLowerCase(java.util.Locale.ROOT)
                + " over " + ticks + " ticks.";
    }

    private static int timeStatus(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        StageClientScene scene = session.clientScene();
        source.sendSuccess(() -> Component.literal("Stage client time: "
                + scene.timeMode().name().toLowerCase(java.util.Locale.ROOT)
                + ", base=" + scene.timeBaseDayTime()
                + (scene.timeMode() == StageClientScene.TimeMode.CYCLE
                ? ", period=" + scene.timeCycleTicks() + " ticks." : ".")), false);
        return 1;
    }

    private static int timeFollow(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        long dayTime = source.getServer().overworld().getDayTime();
        if (!StageSessionManager.setClientTime(player, StageClientScene.TimeMode.FOLLOW, dayTime, 0L)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stage client time follows the Overworld."), true);
        return 1;
    }

    private static int timeFixed(CommandSourceStack source, int dayTime) {
        if (!(source.getEntity() instanceof ServerPlayer player)
                || !StageSessionManager.setClientTime(player, StageClientScene.TimeMode.FIXED, dayTime, 0L)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stage client time fixed at " + dayTime + '.'), true);
        return 1;
    }

    private static int timeCycle(CommandSourceStack source, int periodTicks, Integer startDayTime) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        long start = startDayTime == null
                ? Math.floorMod(source.getServer().overworld().getDayTime(), 24_000L) : startDayTime;
        if (!StageSessionManager.setClientTime(player, StageClientScene.TimeMode.CYCLE, start, periodTicks)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stage client day cycle: " + periodTicks
                + " ticks, starting at " + start + '.'), true);
        return 1;
    }

    private static int exit(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player) || !StageSessionManager.exit(player)) {
            source.sendFailure(Component.literal("No active or preparing stage session."));
            return 0;
        }
        return 1;
    }

    private static int sky(CommandSourceStack source, StageClientScene.SkyMode mode) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        if (!StageSessionManager.setSkyMode(player, mode)) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Dynamic Stage sky: "
                + mode.name().toLowerCase(java.util.Locale.ROOT)), false);
        return 1;
    }

    private static int boundaryStatus(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        StageBoundary boundary = session.boundary();
        String color = boundary.color() == StageBoundary.UNSET_COLOR ? "client fallback"
                : '#' + String.format(java.util.Locale.ROOT, "%06X", boundary.color());
        source.sendSuccess(() -> Component.literal("Stage boundary: " + boundary.width() + " x "
                + boundary.depth() + " x " + boundary.height() + ", color " + color + '.'), false);
        return 1;
    }

    private static int boundarySize(CommandSourceStack source, int width, int depth, int height) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null || !StageSessionManager.setBoundary(player,
                new StageBoundary(width, depth, height, session.boundary().color()))) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stage boundary resized to " + width + " x "
                + depth + " x " + height + '.'), true);
        return 1;
    }

    private static int boundaryColor(CommandSourceStack source, String value) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        if (value.equalsIgnoreCase("client")) {
            if (!StageSessionManager.setBoundary(player,
                    session.boundary().withColor(StageBoundary.UNSET_COLOR))) {
                source.sendFailure(Component.literal("Could not update the stage boundary."));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("Stage boundary color now uses the client fallback."), true);
            return 1;
        }
        String digits = value.startsWith("#") ? value.substring(1)
                : value.startsWith("0x") || value.startsWith("0X") ? value.substring(2) : value;
        final int color;
        try {
            if (digits.length() != 6) {
                throw new NumberFormatException();
            }
            color = Integer.parseInt(digits, 16);
        } catch (NumberFormatException e) {
            source.sendFailure(Component.literal(
                    "Boundary color must be 'client' or a six-digit RGB value, for example FF4858."));
            return 0;
        }
        if (!StageSessionManager.setBoundary(player, session.boundary().withColor(color))) {
            source.sendFailure(Component.literal("Could not update the stage boundary."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stage boundary color set to #"
                + String.format(java.util.Locale.ROOT, "%06X", color) + '.'), true);
        return 1;
    }

    private static int importCMDCamFlight(CommandSourceStack source, String stage, String scene) {
        try {
            Path candidate = Path.of(scene).toAbsolutePath().normalize();
            if (Files.isRegularFile(candidate)) {
                return importCMDCamFileFlight(source, stage, scene, null);
            }
        } catch (RuntimeException ignored) {
            // Treat non-path arguments as saved scene names.
        }
        Path worldRoot = source.getServer().getWorldPath(LevelResource.ROOT);
        try {
            StageFlightAssets.Asset asset = StageFlightAssets.importFromCMDCam(source.getLevel(),
                    worldRoot, stage, scene);
            source.sendSuccess(() -> Component.literal("Imported CMDCam scene '" + scene + "' for '" + stage
                    + "': " + asset.pointCount() + " points, " + asset.durationMillis() + " ms."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not import CMDCam scene: " + e.getMessage()));
            return 0;
        }
    }

    private static int importCMDCamFileFlight(CommandSourceStack source, String stage,
                                               String file, String scene) {
        Path worldRoot = source.getServer().getWorldPath(LevelResource.ROOT);
        try {
            StageFlightAssets.Asset asset = StageFlightAssets.importFromCMDCamFile(
                    Path.of(file), worldRoot, stage, scene);
            source.sendSuccess(() -> Component.literal("Imported external CMDCam flight for '" + stage
                    + "': " + asset.pointCount() + " points, " + asset.durationMillis() + " ms."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not import external CMDCam scene: " + e.getMessage()));
            return 0;
        }
    }

    private static int importJsonFlight(CommandSourceStack source, String stage, String name, int slot) {
        Path worldRoot = source.getServer().getWorldPath(LevelResource.ROOT);
        try {
            StageFlightAssets.Asset asset = StageFlightAssets.importFromInbox(worldRoot, stage, name, slot);
            source.sendSuccess(() -> Component.literal("Imported CMDCam flight for '" + stage + "': "
                    + asset.pointCount() + " points, " + asset.durationMillis() + " ms."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not import stage flight: " + e.getMessage()));
            return 0;
        }
    }

    private static int useLibraryFlight(CommandSourceStack source, String stage, String flightName) {
        Path worldRoot = source.getServer().getWorldPath(LevelResource.ROOT);
        try {
            StageFlightAssets.Asset asset = StageFlightAssets.importFromLibrary(worldRoot, stage, flightName);
            source.sendSuccess(() -> Component.literal("Installed global flight '" + flightName + "' for '"
                    + stage + "': " + asset.pointCount() + " points, " + asset.durationMillis() + " ms."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not install global flight: " + e.getMessage()));
            return 0;
        }
    }

    private static int listLibraryFlights(CommandSourceStack source) {
        java.util.List<String> names = StageFlightAssets.listLibraryFlights();
        source.sendSuccess(() -> Component.literal(names.isEmpty()
                ? "No global Dynamic Stage flights are saved."
                : "Global Dynamic Stage flights: " + String.join(", ", names)), false);
        return names.size();
    }

    private static CompletableFuture<Suggestions> suggestCMDCamScenes(CommandContext<CommandSourceStack> context,
                                                                       SuggestionsBuilder builder) {
        Path worldRoot = context.getSource().getServer().getWorldPath(LevelResource.ROOT);
        return SharedSuggestionProvider.suggest(StageFlightAssets.listCMDCamScenes(
                context.getSource().getLevel(), worldRoot), builder);
    }

    private static CompletableFuture<Suggestions> suggestFlightImports(CommandContext<CommandSourceStack> context,
                                                                        SuggestionsBuilder builder) {
        Path worldRoot = context.getSource().getServer().getWorldPath(LevelResource.ROOT);
        Path inbox = StageFlightAssets.inboxDirectory(worldRoot);
        if (!java.nio.file.Files.isDirectory(inbox)) {
            return builder.buildFuture();
        }
        try (var files = java.nio.file.Files.list(inbox)) {
            return SharedSuggestionProvider.suggest(files
                    .filter(path -> java.nio.file.Files.isRegularFile(path))
                    .map(path -> path.getFileName().toString())
                    .filter(name -> name.endsWith(".json"))
                    .map(name -> name.substring(0, name.length() - ".json".length()))
                    .filter(name -> name.matches("[A-Za-z0-9_-]{1,64}"))
                    .sorted()
                    .toList(), builder);
        } catch (IOException e) {
            return builder.buildFuture();
        }
    }

    private static int clearFlight(CommandSourceStack source, String stage) {
        try {
            if (!StageFlightAssets.clear(source.getServer().getWorldPath(LevelResource.ROOT), stage)) {
                source.sendFailure(Component.literal("Stage '" + stage + "' has no configured flight."));
                return 0;
            }
            return 1;
        } catch (IOException e) {
            source.sendFailure(Component.literal("Could not clear stage flight: " + e.getMessage()));
            return 0;
        }
    }

    private static int flightStatus(CommandSourceStack source, String stage) {
        StageFlightAssets.Asset asset = StageFlightAssets.findConfigured(
                source.getServer().getWorldPath(LevelResource.ROOT), stage);
        if (asset == null) {
            source.sendFailure(Component.literal("Stage '" + stage + "' has no valid configured flight."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Stage flight: " + asset.pointCount() + " points, "
                + asset.durationMillis() + " ms, hash=" + asset.hash() + '.'), false);
        return 1;
    }
}
