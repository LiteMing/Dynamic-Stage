package vibe.liteming.dynamicstage.client.observer;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vibe.liteming.dynamicstage.client.StageTransitionManager;
import vibe.liteming.dynamicstage.client.director.ClientDirectorPreview;
import vibe.liteming.dynamicstage.client.director.StudioCameraController;
import vibe.liteming.dynamicstage.client.stage.ClientStageSession;
import vibe.liteming.dynamicstage.director.StageDirectorEditorService;
import vibe.liteming.dynamicstage.director.StageDirectorManager;
import vibe.liteming.dynamicstage.director.StageDirectorTelemetry;
import vibe.liteming.dynamicstage.flight.StageFlightAssets;
import vibe.liteming.dynamicstage.network.DynamicStageNetwork;
import vibe.liteming.dynamicstage.network.StageDirectorActionPacket;
import vibe.liteming.dynamicstage.platform.StagePlatform;
import vibe.liteming.dynamicstage.stage.StageInstance;
import vibe.liteming.dynamicstage.stage.StageSession;
import vibe.liteming.dynamicstage.stage.StageSessionData;
import vibe.liteming.dynamicstage.stage.StageSessionManager;
import vibe.liteming.dynamicstage.template.StageTemplate;
import vibe.liteming.dynamicstage.template.StageTemplateStore;
import vibe.liteming.dynamicstage.world.StageWorlds;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Coordinates the optional local AI Stage Observer HTTP service with Minecraft client and
 * integrated server threads (sequential non-nested marshaling, zero arbitrary command execution).
 */
public final class StageObserverRuntime {

    private static final Logger LOGGER = LoggerFactory.getLogger(StageObserverRuntime.class);
    private static final long MARSHAL_TIMEOUT_MS = 6_000L;

    @Nullable private static StageObserverServer server;
    private static boolean shutdownHookInstalled;
    private static boolean savedPauseOnLostFocusValid;
    private static boolean savedPauseOnLostFocusValue;

    private StageObserverRuntime() {
    }

    public static void startIfConfigured() {
        if ("true".equalsIgnoreCase(System.getProperty("dynamicstage.observer.enabled"))) {
            try {
                start();
            } catch (IOException e) {
                LOGGER.error("Failed to auto-start Dynamic Stage Observer: {}", e.getMessage());
            }
        }
    }

    public static synchronized int start() throws IOException {
        if (server != null && server.isRunning()) {
            return server.port();
        }
        int port = Integer.getInteger("dynamicstage.observer.port", StageObserverServer.DEFAULT_PORT);
        String explicitToken = System.getProperty("dynamicstage.observer.token");
        Path discovery = StagePlatform.gameDirectory().resolve("dynamicstage").resolve("observer.json")
                .toAbsolutePath().normalize();

        StageObserverServer instance = new StageObserverServer(StageObserverRuntime::route, discovery, explicitToken);
        int bound = instance.start(port);
        server = instance;

        // Prevent Windows focus loss from opening PauseScreen and freezing integrated server during AI runs.
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            mc.execute(() -> {
                if (mc.options != null && !savedPauseOnLostFocusValid) {
                    savedPauseOnLostFocusValue = mc.options.pauseOnLostFocus;
                    savedPauseOnLostFocusValid = true;
                    mc.options.pauseOnLostFocus = false;
                }
            });
        }

        if (!shutdownHookInstalled) {
            shutdownHookInstalled = true;
            Runtime.getRuntime().addShutdownHook(new Thread(StageObserverRuntime::stop, "DynamicStage-Observer-Shutdown"));
        }
        return bound;
    }

    public static synchronized boolean stop() {
        StageObserverCapture.cancelPending("observer_stopped");
        StageObserverServer current = server;
        server = null;
        if (current != null) {
            current.stop();
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            mc.execute(() -> {
                StudioCameraController.clearObserverCamera();
                if (savedPauseOnLostFocusValid && mc.options != null) {
                    mc.options.pauseOnLostFocus = savedPauseOnLostFocusValue;
                    savedPauseOnLostFocusValid = false;
                }
            });
        }
        return current != null;
    }

    public static boolean isRunning() {
        StageObserverServer current = server;
        return current != null && current.isRunning();
    }

    public static int port() {
        StageObserverServer current = server;
        return current != null && current.isRunning() ? current.port() : -1;
    }

    public static Path discoveryPath() {
        return StagePlatform.gameDirectory().resolve("dynamicstage").resolve("observer.json")
                .toAbsolutePath().normalize();
    }

    private static StageObserverServer.HttpResponse route(String method, String path,
                                                          Map<String, String> query, JsonObject body) throws Exception {
        return switch (path) {
            case "/status" -> requireMethod(method, "GET", () -> handleStatus());
            case "/telemetry" -> requireMethod(method, "GET", () -> handleTelemetry(query));
            case "/telemetry/dump" -> requireMethod(method, "POST", () -> handleTelemetryDump(body));
            case "/templates/reload" -> requireMethod(method, "POST", () -> handleTemplatesReload(body));
            case "/stage/start" -> requireMethod(method, "POST", () -> handleStageStart(body));
            case "/stage/exit" -> requireMethod(method, "POST", () -> handleStageExit());
            case "/director/control" -> requireMethod(method, "POST", () -> handleDirectorControl(body));
            case "/director/wait" -> requireMethod(method, "POST", () -> handleDirectorWait(body));
            case "/preview" -> requireMethod(method, "POST", () -> handlePreview(body));
            case "/camera" -> requireMethod(method, "POST", () -> handleCamera(body));
            case "/screenshot" -> requireMethod(method, "POST", () -> handleScreenshot(body));
            default -> StageObserverServer.HttpResponse.error(404, "not_found", "Unknown endpoint: " + path);
        };
    }

    private static StageObserverServer.HttpResponse requireMethod(String actual, String expected,
                                                                  ThrowingSupplier<StageObserverServer.HttpResponse> fn) throws Exception {
        if (!expected.equals(actual)) {
            return StageObserverServer.HttpResponse.error(405, "method_not_allowed", "Expected " + expected);
        }
        return fn.get();
    }

    private static StageObserverServer.HttpResponse handleStatus() throws Exception {
        ClientStatus cs = onClient(() -> {
            Minecraft mc = Minecraft.getInstance();
            String mode = mc.level == null ? "menu" : (mc.getSingleplayerServer() != null ? "singleplayer" : "multiplayer");
            String dim = mc.level == null ? "" : mc.level.dimension().location().toString();
            ClientStageSession.Snapshot snap = ClientStageSession.active();
            String stageId = snap != null ? snap.stageId() : "";
            String instId = snap != null ? snap.instanceId().toString() : "";
            String screenClass = mc.screen == null ? "" : mc.screen.getClass().getSimpleName();
            String gameMode = (mc.gameMode == null || mc.gameMode.getPlayerMode() == null)
                    ? "" : mc.gameMode.getPlayerMode().getName();
            boolean inStage = mc.level != null && StageWorlds.isStageLevel(mc.level);
            return new ClientStatus(mode, dim, inStage, stageId, instId,
                    StudioCameraController.observerPresetName(), ClientDirectorPreview.isEnabled(),
                    ClientDirectorPreview.displayTick(), mc.isWindowActive(), mc.isPaused(),
                    screenClass, StageTransitionManager.active(), gameMode,
                    mc.getFps(), mc.getSingleplayerServer());
        });

        JsonObject json = new JsonObject();
        json.addProperty("ok", true);
        json.addProperty("protocol_version", StageObserverServer.PROTOCOL_VERSION);
        json.addProperty("mode", cs.mode);
        json.addProperty("dimension", cs.dimension);
        json.addProperty("in_stage", cs.inStage);
        json.addProperty("stage_id", cs.stageId);
        json.addProperty("instance_id", cs.instanceId);
        json.addProperty("camera", cs.camera);
        json.addProperty("preview_enabled", cs.previewEnabled);
        json.addProperty("client_display_tick", cs.clientDisplayTick);
        json.addProperty("window_active", cs.windowActive);
        json.addProperty("paused_by_screen", cs.pausedByScreen);
        json.addProperty("screen_class", cs.screenClass);
        json.addProperty("transition_active", cs.transitionActive);
        json.addProperty("player_gamemode", cs.gameMode);
        json.addProperty("fps", cs.fps);

        if (cs.integratedServer != null && !cs.instanceId.isEmpty()) {
            UUID instUuid = UUID.fromString(cs.instanceId);
            String directorRaw = onServer(cs.integratedServer, () -> StageDirectorManager.statusJson(cs.integratedServer, instUuid));
            json.add("director", JsonParser.parseString(directorRaw));
            String blockedReason = "";
            if ("spectator".equals(cs.gameMode) && !cs.previewEnabled) blockedReason = "spectator_player";
            else if (cs.pausedByScreen) blockedReason = "screen_open";
            else if (cs.transitionActive) blockedReason = "transition_active";
            if (!blockedReason.isEmpty()) {
                json.addProperty("director_ticking_blocked_reason", blockedReason);
            }
        }
        return StageObserverServer.HttpResponse.ok(json);
    }

    private static StageObserverServer.HttpResponse handleTelemetry(Map<String, String> query) throws Exception {
        IntegratedServer sp = requireSingleplayer();
        if (sp == null) {
            return StageObserverServer.HttpResponse.error(501, "singleplayer_required",
                    "Use /dstage director capture dump on dedicated servers");
        }
        UUID requestedId = parseUuidNullable(query.get("instance"));
        long sinceSeq = parseLongDefault(query.get("since_seq"), 0L);
        JsonObject snap = onServer(sp, () -> {
            UUID target = requestedId != null ? requestedId : activeSingleplayerInstance(sp);
            return StageDirectorTelemetry.snapshotJson(target, sinceSeq);
        });
        snap.addProperty("ok", true);
        return StageObserverServer.HttpResponse.ok(snap);
    }

    private static StageObserverServer.HttpResponse handleTelemetryDump(JsonObject body) throws Exception {
        IntegratedServer sp = requireSingleplayer();
        if (sp == null) {
            return StageObserverServer.HttpResponse.error(501, "singleplayer_required",
                    "Telemetry dump requires singleplayer integrated server");
        }
        String runName = optString(body, "run", "");
        UUID requestedId = parseUuidNullable(optString(body, "instance", ""));
        StageDirectorTelemetry.DumpResult result = onServer(sp, () -> {
            UUID target = requestedId != null ? requestedId : activeSingleplayerInstance(sp);
            try {
                return StageDirectorTelemetry.dumpTo(StageObserverCapture.capturesRoot(), target, runName);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        JsonObject json = new JsonObject();
        json.addProperty("ok", true);
        json.addProperty("directory", result.directory().toString());
        json.addProperty("summary_file", result.summaryFile().toString());
        json.addProperty("timeline_file", result.timelineFile().toString());
        json.addProperty("event_count", result.eventCount());
        json.addProperty("anomaly_count", result.anomalyCount());
        return StageObserverServer.HttpResponse.ok(json);
    }

    private static StageObserverServer.HttpResponse handleTemplatesReload(JsonObject body) throws Exception {
        IntegratedServer sp = requireSingleplayer();
        if (sp == null) {
            return StageObserverServer.HttpResponse.error(501, "singleplayer_required",
                    "Template reload requires singleplayer integrated server");
        }
        String stageId = optString(body, "stage_id", "");
        JsonObject res = onServer(sp, () -> {
            try {
                StageTemplateStore.ReloadResult templates = StageTemplateStore.reload(sp);
                StageFlightAssets.LibraryReloadResult flights = StageFlightAssets.reloadLibrary();
                // Refresh live active director spec immediately if matching stage is open
                ServerPlayer player = singleplayerOwner(sp);
                if (player != null) {
                    StageSession session = StageSessionManager.get(player).orElse(null);
                    if (session != null && (stageId.isEmpty() || stageId.equals(session.stageId()))) {
                        StageTemplate loaded = StageTemplateStore.load(sp, session.stageId());
                        StageInstance inst = StageSessionData.get(sp).findInstance(session.instanceId()).orElse(null);
                        if (loaded != null && inst != null && loaded.hasDirector()) {
                            StageDirectorEditorService.refreshAfterTemplateEdit(sp, inst, loaded.director());
                        }
                    }
                }
                JsonObject out = new JsonObject();
                out.addProperty("ok", true);
                out.addProperty("templates", templates.templates());
                out.addProperty("flights", flights.flights());
                JsonArray errors = new JsonArray();
                templates.errors().forEach(errors::add);
                flights.errors().forEach(errors::add);
                out.add("errors", errors);
                return out;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        });
        return StageObserverServer.HttpResponse.ok(res);
    }

    private static StageObserverServer.HttpResponse handleStageStart(JsonObject body) throws Exception {
        IntegratedServer sp = requireSingleplayer();
        if (sp == null) {
            return StageObserverServer.HttpResponse.error(501, "singleplayer_required",
                    "Stage start requires singleplayer integrated server");
        }
        String templateId = optString(body, "template", "");
        if (templateId.isEmpty()) {
            return StageObserverServer.HttpResponse.error(400, "missing_template", "Specify 'template'");
        }
        boolean reuse = !body.has("reuse_if_active") || body.get("reuse_if_active").getAsBoolean();
        long waitMs = Math.max(1000L, Math.min(20_000L, optLong(body, "wait_ready_ms", 10_000L)));

        String startOutcome = onServer(sp, () -> {
            ServerPlayer player = singleplayerOwner(sp);
            if (player == null) return "no_player";
            StageSession current = StageSessionManager.get(player).orElse(null);
            if (current != null && reuse && current.stageId().equals(templateId)) {
                return "reused";
            }
            if (current != null) {
                StageSessionManager.exit(player);
                return "exiting_previous";
            }
            try {
                StageTemplate template = StageTemplateStore.load(sp, templateId);
                if (template == null) return "unknown_template";
                return StageSessionManager.createAndEnterTemplate(player, template) ? "started" : "start_failed";
            } catch (IOException e) {
                return "error:" + e.getMessage();
            }
        });

        if ("exiting_previous".equals(startOutcome)) {
            waitUntil(() -> onClient(() -> Minecraft.getInstance().level != null
                    && !StageWorlds.isStageLevel(Minecraft.getInstance().level)
                    && !StageTransitionManager.active()), 6_000L);
            startOutcome = onServer(sp, () -> {
                ServerPlayer player = singleplayerOwner(sp);
                if (player == null) return "no_player";
                try {
                    StageTemplate template = StageTemplateStore.load(sp, templateId);
                    if (template == null) return "unknown_template";
                    return StageSessionManager.createAndEnterTemplate(player, template) ? "started" : "start_failed";
                } catch (IOException e) {
                    return "error:" + e.getMessage();
                }
            });
        }

        if (!"started".equals(startOutcome) && !"reused".equals(startOutcome)) {
            return StageObserverServer.HttpResponse.error(409, "stage_start_failed", startOutcome);
        }

        boolean ready = waitUntil(() -> onClient(() -> Minecraft.getInstance().level != null
                && StageWorlds.isStageLevel(Minecraft.getInstance().level)
                && !StageTransitionManager.active()
                && ClientStageSession.active() != null), waitMs);

        JsonObject json = new JsonObject();
        json.addProperty("ok", ready);
        json.addProperty("outcome", startOutcome);
        json.addProperty("ready", ready);
        json.addProperty("template", templateId);
        return ready ? StageObserverServer.HttpResponse.ok(json)
                : StageObserverServer.HttpResponse.error(504, "stage_entry_timeout", "Stage transition did not finish in time");
    }

    private static StageObserverServer.HttpResponse handleStageExit() throws Exception {
        IntegratedServer sp = requireSingleplayer();
        if (sp == null) {
            return StageObserverServer.HttpResponse.error(501, "singleplayer_required",
                    "Stage exit requires singleplayer integrated server");
        }
        onClient(StudioCameraController::clearObserverCamera);
        boolean exited = onServer(sp, () -> {
            ServerPlayer player = singleplayerOwner(sp);
            return player != null && StageSessionManager.exit(player);
        });
        JsonObject json = new JsonObject();
        json.addProperty("ok", exited);
        return StageObserverServer.HttpResponse.ok(json);
    }

    private static StageObserverServer.HttpResponse handleDirectorControl(JsonObject body) throws Exception {
        String opRaw = optString(body, "op", "").toLowerCase(Locale.ROOT);
        String segId = optString(body, "segment", "");
        int tick = optInt(body, "tick", 0);
        String signal = optString(body, "signal", "");
        if (opRaw.isEmpty()) {
            return StageObserverServer.HttpResponse.error(400, "missing_op",
                    "Specify 'op': start|stop|pause|resume|restart|jump|seek|play_from_here|signal");
        }
        IntegratedServer sp = requireSingleplayer();
        if (sp != null) {
            boolean ok = onServer(sp, () -> {
                ServerPlayer player = singleplayerOwner(sp);
                if (player == null) return false;
                StageSession session = StageSessionManager.get(player).orElse(null);
                if (session == null) return false;
                if ("signal".equals(opRaw)) {
                    return StageDirectorManager.sendSignal(sp, session.instanceId(), signal);
                }
                StageDirectorActionPacket.TransportOp op = parseTransportOp(opRaw);
                if (op == null) return false;
                StageDirectorEditorService.handleAction(player, StageDirectorActionPacket.transport(op, segId, tick));
                return true;
            });
            JsonObject json = new JsonObject();
            json.addProperty("ok", ok);
            json.addProperty("op", opRaw);
            return ok ? StageObserverServer.HttpResponse.ok(json)
                    : StageObserverServer.HttpResponse.error(409, "control_failed", "No active stage or invalid op");
        }
        // Multiplayer OP path via C2S packet
        StageDirectorActionPacket.TransportOp op = parseTransportOp(opRaw);
        if (op == null) {
            return StageObserverServer.HttpResponse.error(400, "unsupported_op", "Unsupported op in multiplayer: " + opRaw);
        }
        boolean sent = onClient(() -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || !mc.player.hasPermissions(2) || !StageWorlds.isStageLevel(mc.level)) {
                return false;
            }
            DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.transport(op, segId, tick));
            return true;
        });
        if (!sent) {
            return StageObserverServer.HttpResponse.error(403, "forbidden", "Requires OP permission inside a stage");
        }
        JsonObject json = new JsonObject();
        json.addProperty("ok", true);
        json.addProperty("op", opRaw);
        return StageObserverServer.HttpResponse.ok(json);
    }

    private static StageObserverServer.HttpResponse handleDirectorWait(JsonObject body) throws Exception {
        IntegratedServer sp = requireSingleplayer();
        if (sp == null) {
            return StageObserverServer.HttpResponse.error(501, "singleplayer_required",
                    "/director/wait requires singleplayer integrated server");
        }
        int deltaTicks = optInt(body, "ticks", -1);
        String untilSegment = optString(body, "until_segment", "");
        int untilTick = optInt(body, "until_tick", -1);
        boolean pauseOnReach = body.has("pause_on_reach") && body.get("pause_on_reach").getAsBoolean();
        long timeoutMs = Math.max(500L, Math.min(60_000L, optLong(body, "timeout_ms", 15_000L)));
        if (deltaTicks <= 0 && untilSegment.isEmpty() && untilTick < 0) {
            return StageObserverServer.HttpResponse.error(400, "missing_condition",
                    "Specify 'ticks', 'until_segment', or 'until_tick'");
        }
        CompletableFuture<String> waiter = onServer(sp, () -> {
            UUID inst = activeSingleplayerInstance(sp);
            if (inst == null) return CompletableFuture.completedFuture("no_active_stage");
            return StageDirectorManager.registerWaiter(inst, deltaTicks, untilSegment, untilTick, pauseOnReach);
        });
        String reason;
        try {
            reason = waiter.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            waiter.cancel(false);
            return StageObserverServer.HttpResponse.error(504, "wait_timeout",
                    "Director did not reach target condition within " + timeoutMs + "ms");
        }
        JsonObject status = onServer(sp, () -> {
            UUID inst = activeSingleplayerInstance(sp);
            return inst == null ? new JsonObject()
                    : JsonParser.parseString(StageDirectorManager.statusJson(sp, inst)).getAsJsonObject();
        });
        JsonObject json = new JsonObject();
        json.addProperty("ok", true);
        json.addProperty("reason", reason);
        json.add("director", status);
        return StageObserverServer.HttpResponse.ok(json);
    }

    private static StageObserverServer.HttpResponse handlePreview(JsonObject body) throws Exception {
        boolean enabled = !body.has("enabled") || body.get("enabled").getAsBoolean();
        boolean sent = onClient(() -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null || !StageWorlds.isStageLevel(mc.level)) {
                return false;
            }
            DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.setPreview(enabled));
            return true;
        });
        if (!sent) {
            return StageObserverServer.HttpResponse.error(409, "not_in_stage", "Enter a stage first");
        }
        JsonObject json = new JsonObject();
        json.addProperty("ok", true);
        json.addProperty("enabled", enabled);
        return StageObserverServer.HttpResponse.ok(json);
    }

    private static StageObserverServer.HttpResponse handleCamera(JsonObject body) throws Exception {
        String preset = optString(body, "preset", "");
        boolean hasLocalPos = body.has("local_pos") && body.get("local_pos").isJsonArray();
        if (preset.isEmpty() && !hasLocalPos) {
            return StageObserverServer.HttpResponse.error(400, "missing_camera_spec",
                    "Provide 'preset' (player|front|overview|top|side) or 'local_pos' + 'yaw' + 'pitch'");
        }
        JsonObject result = onClient(() -> {
            if (!StudioCameraController.canUseObserverCamera() && !"player".equalsIgnoreCase(preset)) {
                return null;
            }
            boolean ok;
            if (!preset.isEmpty()) {
                ok = StudioCameraController.setObserverPreset(preset);
            } else {
                JsonArray arr = body.getAsJsonArray("local_pos");
                if (arr.size() != 3) throw new IllegalArgumentException("local_pos must have 3 numbers");
                Vec3 local = new Vec3(arr.get(0).getAsDouble(), arr.get(1).getAsDouble(), arr.get(2).getAsDouble());
                float yaw = (float) optDouble(body, "yaw", 180.0D);
                float pitch = (float) optDouble(body, "pitch", 20.0D);
                ok = StudioCameraController.setObserverLocalPose(local, yaw, pitch);
            }
            JsonObject out = new JsonObject();
            out.addProperty("ok", ok);
            out.addProperty("camera", StudioCameraController.observerPresetName());
            out.addProperty("yaw", StudioCameraController.yaw());
            out.addProperty("pitch", StudioCameraController.pitch());
            return out;
        });
        if (result == null) {
            return StageObserverServer.HttpResponse.error(403, "forbidden",
                    "Observer camera requires OP or singleplayer owner inside dynamicstage:stg_stage");
        }
        return StageObserverServer.HttpResponse.ok(result);
    }

    private static StageObserverServer.HttpResponse handleScreenshot(JsonObject body) throws Exception {
        String run = optString(body, "run", "live");
        String name = optString(body, "name", "frame_" + System.currentTimeMillis());
        boolean hideGui = !body.has("hide_gui") || body.get("hide_gui").getAsBoolean();
        int settle = optInt(body, "settle_frames", 3);

        CompletableFuture<StageObserverCapture.CaptureResult> future =
                onClient(() -> StageObserverCapture.request(run, name, hideGui, settle));
        StageObserverCapture.CaptureResult captured;
        try {
            captured = future.get(10_000L, TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            String msg = e.getCause() == null ? e.getMessage() : e.getCause().getMessage();
            return StageObserverServer.HttpResponse.error(409, "capture_failed", msg);
        } catch (java.util.concurrent.TimeoutException e) {
            StageObserverCapture.cancelPending("capture_timeout");
            return StageObserverServer.HttpResponse.error(504, "capture_timeout", "Render frame did not complete in time");
        }

        JsonObject json = new JsonObject();
        json.addProperty("ok", true);
        json.addProperty("path", captured.path().toString());
        json.addProperty("width", captured.width());
        json.addProperty("height", captured.height());
        json.addProperty("camera", StudioCameraController.observerPresetName());
        return StageObserverServer.HttpResponse.ok(json);
    }

    // ---- Helpers ----

    @Nullable
    private static IntegratedServer requireSingleplayer() throws Exception {
        return onClient(() -> Minecraft.getInstance().getSingleplayerServer());
    }

    @Nullable
    private static ServerPlayer singleplayerOwner(IntegratedServer sp) {
        if (sp == null) return null;
        var list = sp.getPlayerList().getPlayers();
        return list.isEmpty() ? null : list.get(0);
    }

    @Nullable
    private static UUID activeSingleplayerInstance(IntegratedServer sp) {
        ServerPlayer player = singleplayerOwner(sp);
        if (player == null) return null;
        return StageSessionManager.get(player).map(StageSession::instanceId).orElse(null);
    }

    private static <T> T onClient(Supplier<T> task) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        CompletableFuture<T> future = new CompletableFuture<>();
        mc.execute(() -> {
            try {
                future.complete(task.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return unwrap(future.get(MARSHAL_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    }

    private static void onClient(Runnable task) throws Exception {
        onClient(() -> { task.run(); return Boolean.TRUE; });
    }

    private static <T> T onServer(IntegratedServer sp, Supplier<T> task) throws Exception {
        CompletableFuture<T> future = new CompletableFuture<>();
        sp.execute(() -> {
            try {
                future.complete(task.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return unwrap(future.get(MARSHAL_TIMEOUT_MS, TimeUnit.MILLISECONDS));
    }

    private static <T> T unwrap(T val) {
        return val;
    }

    private static boolean waitUntil(ThrowingSupplier<Boolean> predicate, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (Boolean.TRUE.equals(predicate.get())) {
                return true;
            }
            Thread.sleep(50L);
        }
        return Boolean.TRUE.equals(predicate.get());
    }

    @Nullable
    private static StageDirectorActionPacket.TransportOp parseTransportOp(String raw) {
        return switch (raw) {
            case "start" -> StageDirectorActionPacket.TransportOp.START;
            case "stop" -> StageDirectorActionPacket.TransportOp.STOP;
            case "pause" -> StageDirectorActionPacket.TransportOp.PAUSE;
            case "resume" -> StageDirectorActionPacket.TransportOp.RESUME;
            case "restart" -> StageDirectorActionPacket.TransportOp.RESTART;
            case "jump" -> StageDirectorActionPacket.TransportOp.JUMP;
            case "seek" -> StageDirectorActionPacket.TransportOp.SEEK;
            case "play_from_here" -> StageDirectorActionPacket.TransportOp.PLAY_FROM_HERE;
            default -> null;
        };
    }

    @Nullable
    private static UUID parseUuidNullable(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return null;
        try { return UUID.fromString(raw.trim()); } catch (IllegalArgumentException e) { return null; }
    }

    private static long parseLongDefault(@Nullable String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return Long.parseLong(raw.trim()); } catch (NumberFormatException e) { return fallback; }
    }

    private static String optString(JsonObject obj, String key, String fallback) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString().trim() : fallback;
    }

    private static int optInt(JsonObject obj, String key, int fallback) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsInt() : fallback;
    }

    private static long optLong(JsonObject obj, String key, long fallback) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsLong() : fallback;
    }

    private static double optDouble(JsonObject obj, String key, double fallback) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsDouble() : fallback;
    }

    private record ClientStatus(
            String mode, String dimension, boolean inStage, String stageId, String instanceId,
            String camera, boolean previewEnabled, int clientDisplayTick,
            boolean windowActive, boolean pausedByScreen, String screenClass,
            boolean transitionActive, String gameMode, int fps,
            @Nullable IntegratedServer integratedServer
    ) {
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }
}
