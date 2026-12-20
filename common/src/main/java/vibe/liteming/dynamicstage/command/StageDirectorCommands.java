package vibe.liteming.dynamicstage.command;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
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
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import vibe.liteming.dynamicstage.director.StageDirectorEditorService;
import vibe.liteming.dynamicstage.director.StageDirectorManager;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;
import vibe.liteming.dynamicstage.flight.StageFlightAssets;
import vibe.liteming.dynamicstage.flight.StageFlightCodec;
import vibe.liteming.dynamicstage.flight.StageFlightPresets;
import vibe.liteming.dynamicstage.network.DynamicStageNetwork;
import vibe.liteming.dynamicstage.stage.StageClientScene;
import vibe.liteming.dynamicstage.stage.StageInstance;
import vibe.liteming.dynamicstage.stage.StageSession;
import vibe.liteming.dynamicstage.stage.StageSessionData;
import vibe.liteming.dynamicstage.stage.StageSessionManager;
import vibe.liteming.dynamicstage.template.StageTemplate;
import vibe.liteming.dynamicstage.template.StageTemplateStore;
import vibe.liteming.dynamicstage.world.StageWorlds;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/** Commands for procedural LOD flight presets, template anchor capture, and Stage Director control/authoring. */
final class StageDirectorCommands {

    private StageDirectorCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> flightPresetBranch() {
        RequiredArgumentBuilder<CommandSourceStack, String> preset = Commands.argument("preset", StringArgumentType.word())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(StageFlightPresets.Preset.names(), builder))
                .executes(ctx -> applyPreset(ctx.getSource(), StringArgumentType.getString(ctx, "preset"),
                        null, null, null, null));
        RequiredArgumentBuilder<CommandSourceStack, Double> duration = Commands.argument("duration_sec",
                        DoubleArgumentType.doubleArg(StageFlightPresets.MIN_DURATION_SEC, StageFlightPresets.MAX_DURATION_SEC))
                .executes(ctx -> applyPreset(ctx.getSource(), StringArgumentType.getString(ctx, "preset"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"), null, null, null));
        RequiredArgumentBuilder<CommandSourceStack, Double> magnitude = Commands.argument("speed_or_radius",
                        DoubleArgumentType.doubleArg(0.0D, StageFlightPresets.MAX_RADIUS))
                .executes(ctx -> applyPreset(ctx.getSource(), StringArgumentType.getString(ctx, "preset"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"),
                        DoubleArgumentType.getDouble(ctx, "speed_or_radius"), null, null));
        RequiredArgumentBuilder<CommandSourceStack, Double> yaw = Commands.argument("yaw",
                        DoubleArgumentType.doubleArg(-360.0D, 360.0D))
                .executes(ctx -> applyPreset(ctx.getSource(), StringArgumentType.getString(ctx, "preset"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"),
                        DoubleArgumentType.getDouble(ctx, "speed_or_radius"),
                        DoubleArgumentType.getDouble(ctx, "yaw"), null));
        RequiredArgumentBuilder<CommandSourceStack, Double> roll = Commands.argument("roll",
                        DoubleArgumentType.doubleArg(-StageFlightPresets.MAX_ANGLE, StageFlightPresets.MAX_ANGLE))
                .executes(ctx -> applyPreset(ctx.getSource(), StringArgumentType.getString(ctx, "preset"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"),
                        DoubleArgumentType.getDouble(ctx, "speed_or_radius"),
                        DoubleArgumentType.getDouble(ctx, "yaw"),
                        DoubleArgumentType.getDouble(ctx, "roll")));
        yaw.then(roll);
        magnitude.then(yaw);
        duration.then(magnitude);
        preset.then(duration);
        return Commands.literal("preset").then(preset);
    }

    static LiteralArgumentBuilder<CommandSourceStack> flightPresetSaveBranch() {
        RequiredArgumentBuilder<CommandSourceStack, String> name = Commands.argument("name", StringArgumentType.word());
        RequiredArgumentBuilder<CommandSourceStack, String> preset = Commands.argument("preset", StringArgumentType.word())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(StageFlightPresets.Preset.names(), builder))
                .executes(ctx -> savePreset(ctx.getSource(), StringArgumentType.getString(ctx, "name"),
                        StringArgumentType.getString(ctx, "preset"), null, null, null, null));
        RequiredArgumentBuilder<CommandSourceStack, Double> duration = Commands.argument("duration_sec",
                        DoubleArgumentType.doubleArg(StageFlightPresets.MIN_DURATION_SEC, StageFlightPresets.MAX_DURATION_SEC))
                .executes(ctx -> savePreset(ctx.getSource(), StringArgumentType.getString(ctx, "name"),
                        StringArgumentType.getString(ctx, "preset"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"), null, null, null));
        RequiredArgumentBuilder<CommandSourceStack, Double> magnitude = Commands.argument("speed_or_radius",
                        DoubleArgumentType.doubleArg(0.0D, StageFlightPresets.MAX_RADIUS))
                .executes(ctx -> savePreset(ctx.getSource(), StringArgumentType.getString(ctx, "name"),
                        StringArgumentType.getString(ctx, "preset"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"),
                        DoubleArgumentType.getDouble(ctx, "speed_or_radius"), null, null));
        RequiredArgumentBuilder<CommandSourceStack, Double> yaw = Commands.argument("yaw",
                        DoubleArgumentType.doubleArg(-360.0D, 360.0D))
                .executes(ctx -> savePreset(ctx.getSource(), StringArgumentType.getString(ctx, "name"),
                        StringArgumentType.getString(ctx, "preset"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"),
                        DoubleArgumentType.getDouble(ctx, "speed_or_radius"),
                        DoubleArgumentType.getDouble(ctx, "yaw"), null));
        RequiredArgumentBuilder<CommandSourceStack, Double> roll = Commands.argument("roll",
                        DoubleArgumentType.doubleArg(-StageFlightPresets.MAX_ANGLE, StageFlightPresets.MAX_ANGLE))
                .executes(ctx -> savePreset(ctx.getSource(), StringArgumentType.getString(ctx, "name"),
                        StringArgumentType.getString(ctx, "preset"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"),
                        DoubleArgumentType.getDouble(ctx, "speed_or_radius"),
                        DoubleArgumentType.getDouble(ctx, "yaw"),
                        DoubleArgumentType.getDouble(ctx, "roll")));
        yaw.then(roll);
        magnitude.then(yaw);
        duration.then(magnitude);
        preset.then(duration);
        name.then(preset);
        return Commands.literal("preset-save").then(name);
    }

    static LiteralArgumentBuilder<CommandSourceStack> templateAnchorBranch() {
        RequiredArgumentBuilder<CommandSourceStack, String> template = Commands.argument("template", StringArgumentType.word())
                .suggests((ctx, builder) -> {
                    try {
                        return SharedSuggestionProvider.suggest(
                                StageTemplateStore.list(ctx.getSource().getServer()), builder);
                    } catch (IOException | RuntimeException e) {
                        return builder.buildFuture();
                    }
                });
        template.then(Commands.argument("x", IntegerArgumentType.integer())
                .then(Commands.argument("y", IntegerArgumentType.integer())
                        .then(Commands.argument("z", IntegerArgumentType.integer())
                                .executes(ctx -> setTemplateAnchor(
                                        ctx.getSource(),
                                        StringArgumentType.getString(ctx, "template"),
                                        null,
                                        new BlockPos(
                                                IntegerArgumentType.getInteger(ctx, "x"),
                                                IntegerArgumentType.getInteger(ctx, "y"),
                                                IntegerArgumentType.getInteger(ctx, "z")))))));
        template.then(Commands.argument("lod_pack", ResourceLocationArgument.id())
                .then(Commands.argument("x", IntegerArgumentType.integer())
                        .then(Commands.argument("y", IntegerArgumentType.integer())
                                .then(Commands.argument("z", IntegerArgumentType.integer())
                                        .executes(ctx -> setTemplateAnchor(
                                                ctx.getSource(),
                                                StringArgumentType.getString(ctx, "template"),
                                                ResourceLocationArgument.getId(ctx, "lod_pack"),
                                                new BlockPos(
                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                        IntegerArgumentType.getInteger(ctx, "y"),
                                                        IntegerArgumentType.getInteger(ctx, "z"))))))));
        return Commands.literal("anchor").then(template);
    }

    static LiteralArgumentBuilder<CommandSourceStack> directorBranch() {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("director")
                .requires(source -> source.hasPermission(2));

        root.then(Commands.literal("status").executes(ctx -> status(ctx.getSource())));
        root.then(Commands.literal("start").executes(ctx -> start(ctx.getSource())));
        root.then(Commands.literal("stop").executes(ctx -> stop(ctx.getSource())));
        root.then(Commands.literal("pause").executes(ctx -> pause(ctx.getSource())));
        root.then(Commands.literal("resume").executes(ctx -> resume(ctx.getSource())));
        root.then(Commands.literal("restart").executes(ctx -> restart(ctx.getSource())));

        root.then(Commands.literal("jump")
                .then(Commands.argument("segment", StringArgumentType.word())
                        .suggests(StageDirectorCommands::suggestSegments)
                        .executes(ctx -> jump(ctx.getSource(), StringArgumentType.getString(ctx, "segment")))));

        root.then(Commands.literal("seek")
                .then(Commands.argument("tick", IntegerArgumentType.integer(0, StageDirectorSpec.MAX_DURATION_TICKS))
                        .executes(ctx -> seek(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "tick")))));

        root.then(Commands.literal("signal")
                .then(Commands.argument("name", StringArgumentType.word())
                        .executes(ctx -> signal(ctx.getSource(), StringArgumentType.getString(ctx, "name")))));

        root.then(Commands.literal("preview")
                .then(Commands.literal("on").executes(ctx -> preview(ctx.getSource(), true)))
                .then(Commands.literal("off").executes(ctx -> preview(ctx.getSource(), false))));

        root.then(Commands.literal("capture")
                .then(Commands.literal("dump")
                        .executes(ctx -> dumpTelemetry(ctx.getSource(), ""))
                        .then(Commands.argument("run_name", StringArgumentType.word())
                                .executes(ctx -> dumpTelemetry(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "run_name"))))));

        // In-world authoring commands
        RequiredArgumentBuilder<CommandSourceStack, String> addSegId = Commands.argument("id", StringArgumentType.word())
                .executes(ctx -> addSegment(ctx.getSource(), StringArgumentType.getString(ctx, "id"), 600, "timer"));
        RequiredArgumentBuilder<CommandSourceStack, Integer> addSegDur = Commands.argument("duration_ticks",
                        IntegerArgumentType.integer(1, StageDirectorSpec.MAX_DURATION_TICKS))
                .executes(ctx -> addSegment(ctx.getSource(), StringArgumentType.getString(ctx, "id"),
                        IntegerArgumentType.getInteger(ctx, "duration_ticks"), "timer"));
        RequiredArgumentBuilder<CommandSourceStack, String> addSegAdv = Commands.argument("advance", StringArgumentType.word())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                        List.of("timer", "cleared", "objective_defeated", "enter_box", "signal"), builder))
                .executes(ctx -> addSegment(ctx.getSource(), StringArgumentType.getString(ctx, "id"),
                        IntegerArgumentType.getInteger(ctx, "duration_ticks"),
                        StringArgumentType.getString(ctx, "advance")));
        addSegDur.then(addSegAdv);
        addSegId.then(addSegDur);
        root.then(Commands.literal("add-segment").then(addSegId));

        RequiredArgumentBuilder<CommandSourceStack, String> addPtRole = Commands.argument("role", StringArgumentType.word())
                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(List.of("mob", "boss", "objective"), builder))
                .executes(ctx -> addSpawnPoint(ctx.getSource(),
                        StringArgumentType.getString(ctx, "segment"),
                        IntegerArgumentType.getInteger(ctx, "at_tick"),
                        StringArgumentType.getString(ctx, "entity_type"),
                        StringArgumentType.getString(ctx, "role")));
        RequiredArgumentBuilder<CommandSourceStack, String> addPtEntity = Commands.argument("entity_type",
                        StringArgumentType.string())
                .executes(ctx -> addSpawnPoint(ctx.getSource(),
                        StringArgumentType.getString(ctx, "segment"),
                        IntegerArgumentType.getInteger(ctx, "at_tick"),
                        StringArgumentType.getString(ctx, "entity_type"),
                        "mob"))
                .then(addPtRole);
        root.then(Commands.literal("add-point")
                .then(Commands.argument("segment", StringArgumentType.word())
                        .suggests(StageDirectorCommands::suggestSegments)
                        .then(Commands.argument("at_tick", IntegerArgumentType.integer(0, StageDirectorSpec.MAX_DURATION_TICKS))
                                .then(addPtEntity))));

        root.then(Commands.literal("add-cue")
                .then(Commands.argument("segment", StringArgumentType.word())
                        .suggests(StageDirectorCommands::suggestSegments)
                        .then(Commands.argument("at_tick", IntegerArgumentType.integer(0, StageDirectorSpec.MAX_DURATION_TICKS))
                                .then(Commands.argument("cue_id", StringArgumentType.string())
                                        .executes(ctx -> addCuePoint(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "segment"),
                                                IntegerArgumentType.getInteger(ctx, "at_tick"),
                                                StringArgumentType.getString(ctx, "cue_id")))))));

        root.then(Commands.literal("remove-point")
                .then(Commands.argument("segment", StringArgumentType.word())
                        .suggests(StageDirectorCommands::suggestSegments)
                        .then(Commands.argument("point_id", StringArgumentType.word())
                                .executes(ctx -> removePoint(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "segment"),
                                        StringArgumentType.getString(ctx, "point_id"))))));

        RequiredArgumentBuilder<CommandSourceStack, String> setFlTarget = Commands.argument("preset_or_clear",
                        StringArgumentType.word())
                .suggests((ctx, builder) -> {
                    java.util.ArrayList<String> options = new java.util.ArrayList<>(StageFlightPresets.Preset.names());
                    options.add("clear");
                    options.addAll(StageFlightAssets.listLibraryFlights());
                    return SharedSuggestionProvider.suggest(options, builder);
                })
                .executes(ctx -> setSegmentFlight(ctx.getSource(),
                        StringArgumentType.getString(ctx, "segment"),
                        StringArgumentType.getString(ctx, "preset_or_clear"), null, null, null, null));
        RequiredArgumentBuilder<CommandSourceStack, Double> setFlDur = Commands.argument("duration_sec",
                        DoubleArgumentType.doubleArg(StageFlightPresets.MIN_DURATION_SEC, StageFlightPresets.MAX_DURATION_SEC))
                .executes(ctx -> setSegmentFlight(ctx.getSource(),
                        StringArgumentType.getString(ctx, "segment"),
                        StringArgumentType.getString(ctx, "preset_or_clear"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"), null, null, null));
        RequiredArgumentBuilder<CommandSourceStack, Double> setFlMag = Commands.argument("speed_or_radius",
                        DoubleArgumentType.doubleArg(0.0D, StageFlightPresets.MAX_RADIUS))
                .executes(ctx -> setSegmentFlight(ctx.getSource(),
                        StringArgumentType.getString(ctx, "segment"),
                        StringArgumentType.getString(ctx, "preset_or_clear"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"),
                        DoubleArgumentType.getDouble(ctx, "speed_or_radius"), null, null));
        RequiredArgumentBuilder<CommandSourceStack, Double> setFlYaw = Commands.argument("yaw",
                        DoubleArgumentType.doubleArg(-360.0D, 360.0D))
                .executes(ctx -> setSegmentFlight(ctx.getSource(),
                        StringArgumentType.getString(ctx, "segment"),
                        StringArgumentType.getString(ctx, "preset_or_clear"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"),
                        DoubleArgumentType.getDouble(ctx, "speed_or_radius"),
                        DoubleArgumentType.getDouble(ctx, "yaw"), null));
        RequiredArgumentBuilder<CommandSourceStack, Double> setFlRoll = Commands.argument("roll",
                        DoubleArgumentType.doubleArg(-StageFlightPresets.MAX_ANGLE, StageFlightPresets.MAX_ANGLE))
                .executes(ctx -> setSegmentFlight(ctx.getSource(),
                        StringArgumentType.getString(ctx, "segment"),
                        StringArgumentType.getString(ctx, "preset_or_clear"),
                        DoubleArgumentType.getDouble(ctx, "duration_sec"),
                        DoubleArgumentType.getDouble(ctx, "speed_or_radius"),
                        DoubleArgumentType.getDouble(ctx, "yaw"),
                        DoubleArgumentType.getDouble(ctx, "roll")));
        setFlYaw.then(setFlRoll);
        setFlMag.then(setFlYaw);
        setFlDur.then(setFlMag);
        setFlTarget.then(setFlDur);
        root.then(Commands.literal("set-flight")
                .then(Commands.argument("segment", StringArgumentType.word())
                        .suggests(StageDirectorCommands::suggestSegments)
                        .then(setFlTarget)));

        return root;
    }

    private static CompletableFuture<Suggestions> suggestSegments(CommandContext<CommandSourceStack> ctx,
                                                                  SuggestionsBuilder builder) {
        if (ctx.getSource().getEntity() instanceof ServerPlayer player) {
            StageSession session = StageSessionManager.get(player).orElse(null);
            if (session != null) {
                return SharedSuggestionProvider.suggest(
                        StageDirectorManager.segmentIds(ctx.getSource().getServer(),
                                session.instanceId(), session.stageId()), builder);
            }
        }
        return builder.buildFuture();
    }

    private static StageFlightPresets.PresetSpec buildPresetSpec(String rawPreset, Double durationSec,
                                                                 Double magnitude, Double yaw, Double roll) {
        StageFlightPresets.Preset preset = StageFlightPresets.Preset.parse(rawPreset);
        StageFlightPresets.PresetSpec def = StageFlightPresets.PresetSpec.defaults(preset);
        return new StageFlightPresets.PresetSpec(
                preset,
                durationSec == null ? def.durationSec() : durationSec,
                magnitude == null ? def.magnitude() : magnitude,
                yaw == null ? def.yawDeg() : yaw,
                def.pitchDeg(),
                roll == null ? def.rollDeg() : roll,
                def.loop());
    }

    private static int applyPreset(CommandSourceStack source, String rawPreset, Double durationSec,
                                   Double magnitude, Double yaw, Double roll) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null) {
            source.sendFailure(Component.literal("No active stage instance."));
            return 0;
        }
        try {
            StageFlightPresets.PresetSpec spec = buildPresetSpec(rawPreset, durationSec, magnitude, yaw, roll);
            StageFlightCodec.Scene compiled = StageFlightPresets.compile(spec);
            StageFlightAssets.Asset asset = StageFlightAssets.install(
                    source.getServer().getWorldPath(LevelResource.ROOT), session.stageId(), compiled.json());
            if (!StageSessionManager.setFlight(player, asset, StageClientScene.Transition.FADE, 16)) {
                source.sendFailure(Component.literal("Could not apply preset flight to the active stage."));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("Applied LOD flight preset '" + spec.preset().serializedName()
                    + "' (" + spec.durationSec() + "s, mag=" + spec.magnitude() + ", yaw=" + spec.yawDeg()
                    + ", roll=" + spec.rollDeg() + ")."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not apply flight preset: " + e.getMessage()));
            return 0;
        }
    }

    private static int savePreset(CommandSourceStack source, String name, String rawPreset, Double durationSec,
                                  Double magnitude, Double yaw, Double roll) {
        try {
            StageFlightPresets.PresetSpec spec = buildPresetSpec(rawPreset, durationSec, magnitude, yaw, roll);
            StageFlightCodec.Scene compiled = StageFlightPresets.compile(spec);
            StageFlightAssets.saveToLibrary(name, compiled);
            source.sendSuccess(() -> Component.literal("Saved LOD flight preset '" + spec.preset().serializedName()
                    + "' to global flight library as '" + name + ".json'."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not save flight preset: " + e.getMessage()));
            return 0;
        }
    }

    private static int setTemplateAnchor(CommandSourceStack source, String templateId,
                                         ResourceLocation lodPack, BlockPos anchor) {
        try {
            StageTemplate existing = StageTemplateStore.load(source.getServer(), templateId);
            if (existing == null) {
                source.sendFailure(Component.literal("Unknown stage template '" + templateId + "'."));
                return 0;
            }
            StageTemplate updated = lodPack != null
                    ? existing.withLodBackdrop(lodPack, anchor)
                    : existing.withLodAnchor(anchor);
            StageTemplateStore.save(updated);
            notifyTemplateList(source.getServer());
            if (lodPack != null) {
                source.sendSuccess(() -> Component.literal("Bound template '" + templateId + "' LOD pack to '"
                        + lodPack + "' at anchor [" + anchor.getX() + ", " + anchor.getY() + ", "
                        + anchor.getZ() + "]."), true);
            } else {
                source.sendSuccess(() -> Component.literal("Updated template '" + templateId + "' LOD anchor to ["
                        + anchor.getX() + ", " + anchor.getY() + ", " + anchor.getZ() + "]."), true);
            }
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not update template LOD backdrop: " + e.getMessage()));
            return 0;
        }
    }

    private static int status(CommandSourceStack source) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        String json = StageDirectorManager.statusJson(source.getServer(), session.instanceId());
        source.sendSuccess(() -> Component.literal("Stage Director: " + json), false);
        return 1;
    }

    private static int start(CommandSourceStack source) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        MinecraftServer server = source.getServer();
        StageInstance instance = StageSessionData.get(server).findInstance(session.instanceId()).orElse(null);
        if (instance == null) {
            source.sendFailure(Component.literal("Active stage instance not found."));
            return 0;
        }
        try {
            StageTemplate template = StageTemplateStore.load(server, session.stageId());
            if (template == null || !template.hasDirector()) {
                source.sendFailure(Component.literal("Template '" + session.stageId() + "' has no director segments."));
                return 0;
            }
            StageDirectorManager.start(server, instance, template.director(), 0);
            source.sendSuccess(() -> Component.literal("Started Stage Director for '" + session.stageId() + "'."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not start director: " + e.getMessage()));
            return 0;
        }
    }

    private static int stop(CommandSourceStack source) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        StageDirectorManager.stop(source.getServer(), session.instanceId(), true);
        source.sendSuccess(() -> Component.literal("Stopped Stage Director and cleared spawned entities."), true);
        return 1;
    }

    private static int pause(CommandSourceStack source) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        if (!StageDirectorManager.pause(source.getServer(), session.instanceId())) {
            source.sendFailure(Component.literal("No active Stage Director in this instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Paused Stage Director."), true);
        return 1;
    }

    private static int resume(CommandSourceStack source) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        if (!StageDirectorManager.resume(source.getServer(), session.instanceId())) {
            source.sendFailure(Component.literal("No active Stage Director in this instance."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Resumed Stage Director."), true);
        return 1;
    }

    private static int restart(CommandSourceStack source) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        if (!StageDirectorManager.restart(source.getServer(), session.instanceId())) {
            return start(source);
        }
        source.sendSuccess(() -> Component.literal("Restarted Stage Director from segment 0."), true);
        return 1;
    }

    private static int jump(CommandSourceStack source, String segmentId) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        if (!StageDirectorManager.jumpToSegment(source.getServer(), session.instanceId(), segmentId)) {
            source.sendFailure(Component.literal("Could not jump to segment '" + segmentId + "'."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Jumped Stage Director to segment '" + segmentId + "'."), true);
        return 1;
    }

    private static int seek(CommandSourceStack source, int tick) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        if (!StageDirectorManager.seek(source.getServer(), session.instanceId(), tick)) {
            source.sendFailure(Component.literal("No active Stage Director to seek."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Seeked Stage Director to tick " + tick + '.'), true);
        return 1;
    }

    private static int signal(CommandSourceStack source, String signalName) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        if (!StageDirectorManager.sendSignal(source.getServer(), session.instanceId(), signalName)) {
            source.sendFailure(Component.literal("No active Stage Director to receive signal."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Sent director signal '" + signalName + "'."), true);
        return 1;
    }

    private static int preview(CommandSourceStack source, boolean enabled) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return 0;
        }
        if (!StageDirectorEditorService.setPreviewEnabled(player, enabled)) {
            source.sendFailure(Component.literal("Join a stage instance first to toggle 3D Director Preview."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("3D Director Preview " + (enabled ? "enabled." : "disabled.")), false);
        return 1;
    }

    private static int dumpTelemetry(CommandSourceStack source, String runName) {
        java.util.UUID instanceId = null;
        if (source.getEntity() instanceof ServerPlayer player) {
            instanceId = StageSessionManager.get(player).map(StageSession::instanceId).orElse(null);
        }
        try {
            java.nio.file.Path root = vibe.liteming.dynamicstage.platform.StagePlatform.gameDirectory()
                    .resolve("dynamicstage").resolve("captures").toAbsolutePath().normalize();
            var result = vibe.liteming.dynamicstage.director.StageDirectorTelemetry.dumpTo(root, instanceId, runName);
            source.sendSuccess(() -> Component.literal("Dumped Stage Director telemetry ("
                    + result.eventCount() + " events, " + result.anomalyCount() + " anomalies) to "
                    + result.directory()), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not dump director telemetry: " + e.getMessage()));
            return 0;
        }
    }

    private static int addSegment(CommandSourceStack source, String segmentId, int durationTicks, String rawAdvance) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        try {
            StageTemplate template = requireTemplate(source.getServer(), session.stageId());
            StageDirectorSpec.AdvanceMode advance = StageDirectorSpec.AdvanceMode.valueOf(
                    rawAdvance.toUpperCase(Locale.ROOT));
            StageDirectorSpec.Segment segment = new StageDirectorSpec.Segment(
                    segmentId, segmentId, durationTicks, advance, 0, "", "", List.of(), null, List.of(), List.of());
            StageDirectorSpec updatedSpec = template.director().withSegment(segment);
            saveAndRefreshDirector(source.getServer(), session, template.withDirector(updatedSpec));
            source.sendSuccess(() -> Component.literal("Saved director segment '" + segmentId + "' ("
                    + durationTicks + " ticks, advance=" + rawAdvance + ") to template '" + template.id() + "'."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not add director segment: " + e.getMessage()));
            return 0;
        }
    }

    private static int addSpawnPoint(CommandSourceStack source, String segmentId, int atTick,
                                     String entityType, String rawRole) {
        if (!(source.getEntity() instanceof ServerPlayer player)) return 0;
        StageSession session = activeSession(source);
        if (session == null) return 0;
        try {
            StageTemplate template = requireTemplate(source.getServer(), session.stageId());
            StageDirectorSpec.Segment segment = requireSegment(template, segmentId);
            StageDirectorSpec.EventSpec.Role role = StageDirectorSpec.EventSpec.Role.valueOf(
                    rawRole.toUpperCase(Locale.ROOT));
            Vec3 local = roundVec(player.position().subtract(Vec3.atLowerCornerOf(session.stageOrigin())));
            String pointId = nextEventId(segment, "spawn");
            StageDirectorSpec.EventSpec event = new StageDirectorSpec.EventSpec(
                    pointId, atTick, 1, 0, "", local, roundFloat(player.getYRot()), roundFloat(player.getXRot()),
                    StageDirectorSpec.EventSpec.Kind.SPAWN_ENTITY, entityType, "", role, "", "{}", "");
            StageDirectorSpec updatedSpec = template.director().withSegment(segment.withEvent(event));
            saveAndRefreshDirector(source.getServer(), session, template.withDirector(updatedSpec));
            source.sendSuccess(() -> Component.literal("Added spawn point '" + pointId + "' (" + entityType
                    + ", role=" + rawRole + ", t=" + atTick + ") at local [" + local.x + ", " + local.y + ", "
                    + local.z + "]."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not add spawn point: " + e.getMessage()));
            return 0;
        }
    }

    private static int addCuePoint(CommandSourceStack source, String segmentId, int atTick, String cueId) {
        if (!(source.getEntity() instanceof ServerPlayer player)) return 0;
        StageSession session = activeSession(source);
        if (session == null) return 0;
        try {
            StageTemplate template = requireTemplate(source.getServer(), session.stageId());
            StageDirectorSpec.Segment segment = requireSegment(template, segmentId);
            Vec3 local = roundVec(player.position().subtract(Vec3.atLowerCornerOf(session.stageOrigin())));
            String pointId = nextEventId(segment, "cue");
            StageDirectorSpec.EventSpec event = new StageDirectorSpec.EventSpec(
                    pointId, atTick, 1, 0, "", local, roundFloat(player.getYRot()), roundFloat(player.getXRot()),
                    StageDirectorSpec.EventSpec.Kind.CUE, "", "", StageDirectorSpec.EventSpec.Role.MOB,
                    cueId, "{}", "");
            StageDirectorSpec updatedSpec = template.director().withSegment(segment.withEvent(event));
            saveAndRefreshDirector(source.getServer(), session, template.withDirector(updatedSpec));
            source.sendSuccess(() -> Component.literal("Added cue point '" + pointId + "' (" + cueId
                    + ", t=" + atTick + ") at local [" + local.x + ", " + local.y + ", " + local.z + "]."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not add cue point: " + e.getMessage()));
            return 0;
        }
    }

    private static int removePoint(CommandSourceStack source, String segmentId, String pointId) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        try {
            StageTemplate template = requireTemplate(source.getServer(), session.stageId());
            StageDirectorSpec.Segment segment = requireSegment(template, segmentId);
            StageDirectorSpec.Segment updated = segment.withoutEvent(pointId);
            if (updated.events().size() == segment.events().size()) {
                source.sendFailure(Component.literal("No point '" + pointId + "' in segment '" + segmentId + "'."));
                return 0;
            }
            saveAndRefreshDirector(source.getServer(), session,
                    template.withDirector(template.director().withSegment(updated)));
            source.sendSuccess(() -> Component.literal("Removed point '" + pointId + "' from segment '"
                    + segmentId + "'."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not remove point: " + e.getMessage()));
            return 0;
        }
    }

    private static int setSegmentFlight(CommandSourceStack source, String segmentId, String target,
                                        Double durationSec, Double magnitude, Double yaw, Double roll) {
        StageSession session = activeSession(source);
        if (session == null) return 0;
        try {
            StageTemplate template = requireTemplate(source.getServer(), session.stageId());
            StageDirectorSpec.Segment segment = requireSegment(template, segmentId);
            StageDirectorSpec.FlightRef flightRef;
            if ("clear".equalsIgnoreCase(target) || "none".equalsIgnoreCase(target)) {
                flightRef = StageDirectorSpec.FlightRef.clear(StageClientScene.Transition.FADE, 16);
            } else if (StageFlightPresets.Preset.names().contains(target.toLowerCase(Locale.ROOT))) {
                StageFlightPresets.PresetSpec spec = buildPresetSpec(target, durationSec, magnitude, yaw, roll);
                flightRef = StageDirectorSpec.FlightRef.preset(spec, StageClientScene.Transition.FADE, 16);
            } else {
                flightRef = StageDirectorSpec.FlightRef.library(target, StageClientScene.Transition.FADE, 16);
            }
            saveAndRefreshDirector(source.getServer(), session,
                    template.withDirector(template.director().withSegment(
                            segment.withFlightClips(List.of(new StageDirectorSpec.FlightClip("cam_1", 0, flightRef))))));
            source.sendSuccess(() -> Component.literal("Updated segment '" + segmentId + "' flight to '"
                    + target + "'."), true);
            return 1;
        } catch (IOException | RuntimeException e) {
            source.sendFailure(Component.literal("Could not set segment flight: " + e.getMessage()));
            return 0;
        }
    }

    private static StageSession activeSession(CommandSourceStack source) {
        if (!(source.getEntity() instanceof ServerPlayer player)) {
            return null;
        }
        StageSession session = StageSessionManager.get(player).orElse(null);
        if (session == null) {
            source.sendFailure(Component.literal("No active stage instance."));
        }
        return session;
    }

    private static StageTemplate requireTemplate(MinecraftServer server, String stageId) throws IOException {
        StageTemplate template = StageTemplateStore.load(server, stageId);
        if (template == null) {
            throw new IOException("No saved template exists for active stage '" + stageId
                    + "'. Save one with /dstage template save " + stageId + " first.");
        }
        return template;
    }

    private static StageDirectorSpec.Segment requireSegment(StageTemplate template, String segmentId) throws IOException {
        StageDirectorSpec.Segment segment = template.director().findSegment(segmentId);
        if (segment == null) {
            throw new IOException("Unknown director segment '" + segmentId
                    + "'. Create it with /dstage director add-segment " + segmentId + ".");
        }
        return segment;
    }

    private static void saveAndRefreshDirector(MinecraftServer server, StageSession session, StageTemplate updated)
            throws IOException {
        StageTemplateStore.save(updated);
        notifyTemplateList(server);
        StageInstance instance = StageSessionData.get(server).findInstance(session.instanceId()).orElse(null);
        if (instance != null) {
            StageDirectorEditorService.refreshAfterTemplateEdit(server, instance, updated.director());
        }
    }

    private static void notifyTemplateList(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.hasPermissions(2)) {
                DynamicStageNetwork.sendTemplateList(player);
            }
        }
    }

    private static String nextEventId(StageDirectorSpec.Segment segment, String prefix) {
        int index = segment.events().size() + 1;
        while (true) {
            String candidate = prefix + "_" + index;
            boolean exists = segment.events().stream().anyMatch(e -> e.id().equals(candidate));
            if (!exists) {
                return candidate;
            }
            index++;
        }
    }

    private static Vec3 roundVec(Vec3 vec) {
        return new Vec3(
                Math.round(vec.x * 100.0D) / 100.0D,
                Math.round(vec.y * 100.0D) / 100.0D,
                Math.round(vec.z * 100.0D) / 100.0D);
    }

    private static float roundFloat(float value) {
        return Math.round(value * 10.0F) / 10.0F;
    }
}
