package vibe.liteming.dynamicstage.client.director;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vibe.liteming.dynamicstage.client.stage.ClientStageSession;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;
import vibe.liteming.dynamicstage.flight.StageFlightKeyframes;
import vibe.liteming.dynamicstage.flight.StageFlightPresets;
import vibe.liteming.dynamicstage.network.DynamicStageNetwork;
import vibe.liteming.dynamicstage.network.StageDirectorActionPacket;
import vibe.liteming.dynamicstage.network.StageDirectorStatePacket;
import vibe.liteming.dynamicstage.stage.StageClientScene;
import vibe.liteming.dynamicstage.world.StageWorlds;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Zero-hard-dependency reflection bridge to ApricityUI (supports both 1.3.2
 * {@code com.sighs.apricityui.screen.ApricityScreen} and newer
 * {@code com.sighs.apricityui.instance.screen.ApricityScreen}).
 *
 * <p>Drives the semi-transparent docked Multi-Track Timeline + Inspector Studio entirely from Java,
 * tracking {@code Document.getRefreshGeneration()} so window resizes and AUI reloads rebind cleanly.</p>
 */
public final class AuiDirectorEditorBridge {

    private static final Logger LOGGER = LoggerFactory.getLogger(AuiDirectorEditorBridge.class);
    private static final String TEMPLATE_PATH = "dynamicstage/director_editor.html";

    private static boolean apiChecked;
    private static boolean apiAvailable;
    private static Constructor<?> screenCtor;
    private static Method setPauseGame;
    private static Method setShowDefaultBackground;
    private static Method getLinkedDocument;
    private static Method docGetRefreshGeneration;
    private static Method docGetElementById;
    private static Method docCreateElement;
    private static Method docGetViewportSize;
    private static Method docScreenToDocPos;
    private static Method docHitTest;
    private static Constructor<?> posCtor;
    private static java.lang.reflect.Field posXField;
    private static java.lang.reflect.Field posYField;
    private static java.lang.reflect.Field elTagNameField;
    private static Method sizeWidth;
    private static Method sizeHeight;
    private static Method elSetTextContent;
    private static Method elSetAttribute;
    private static Method elGetValue;
    private static Method elSetValue;
    private static Method elAppendChild;
    private static Method elRemoveChild;
    private static Method elGetChildren;
    private static Method elSetInlineStyleProperty;
    private static Method elAddEventListener;
    private static Method elGetAttribute;
    private static Method docAddEventListener;
    private static Method docGetFocusedElement;
    private static Method docSetFocusedElement;
    private static Method elGetBoundingClientRect;
    private static java.lang.reflect.Field domRectLeftField;
    private static java.lang.reflect.Field domRectWidthField;
    private static java.lang.reflect.Field mouseEventClientXField;
    private static java.lang.reflect.Field keyEventKeyCodeField;
    private static java.lang.reflect.Field keyEventControlField;
    private static java.lang.reflect.Field keyEventShiftField;
    private static java.lang.reflect.Field keyEventMetaField;
    private static java.lang.reflect.Field keyEventRepeatField;
    private static java.lang.reflect.Field eventTargetField;
    private static Method eventPreventDefault;

    private static final List<String> ALL_TRACKS = List.of(
            "flight", "effects", "music", "spawns", "scripts", "scale", "boundary", "backdrop");
    private static final List<String> ALL_TABS = List.of("point", "flight", "effect", "music", "stage");
    private static final java.util.Map<String, Boolean> TRACK_VISIBILITY_OVERRIDES = new java.util.HashMap<>();
    private static final java.util.Map<String, Boolean> TRACK_AUTO_VISIBLE = new java.util.HashMap<>();
    private static final java.util.Map<String, Boolean> TRACK_HAS_CONTENT = new java.util.HashMap<>();
    private static final TimelineViewport VIEWPORT = new TimelineViewport();
    private static double currentTimelineDockHeight = 174.0D;

    private static boolean panningTimeline;
    private static double panStartClientX;
    private static double panStartViewTick;
    @Nullable private static Object panRefLaneEl;

    private enum ClipDragMode {
        NONE,
        FLIGHT_TRIM_START, FLIGHT_BODY_MOVE, FLIGHT_RESIZE,
        EFFECT_TRIM_START, EFFECT_BODY_MOVE, EFFECT_RESIZE,
        EVENT_BODY_MOVE,
        SCALE_KEY_MOVE, BOUNDARY_KEY_MOVE
    }

    @Nullable private static Screen activeScreen;
    @Nullable private static Object boundDocument;
    private static long boundGeneration = Long.MIN_VALUE;
    private static long renderedRevision = Long.MIN_VALUE;
    private static int lastRenderedTick = -1;
    private static String activeTab = "point";
    private static boolean scrubbingSlider;
    private static boolean scrubbingTimelineLane;
    @Nullable private static Object scrubLaneEl;
    private static int scrubAxisMax = 600;
    private static int scrubPendingTick = -1;

    private static ClipDragMode clipDragMode = ClipDragMode.NONE;
    @Nullable private static String dragClipId;
    @Nullable private static Object dragClipEl;
    @Nullable private static Object dragLaneEl;
    private static int dragAxisMax = 600;
    private static int dragClipStartTick = 0;
    private static int dragClipDurationTicks = 100;
    private static int dragGrabOffsetTick = 0;
    private static double dragStartClientX = Double.NaN;
    private static boolean dragMoved = false;
    private static double dragPendingValue = -1.0D;
    private static final double DRAG_THRESHOLD_PX = 5.0D;

    private static boolean draggingKeyframeNode;
    @Nullable private static String dragKfClipId;
    private static int dragKfIndex = -1;
    @Nullable private static Object dragKfMarkerEl;
    @Nullable private static Object dragKfLaneEl;
    private static double dragKfClipLeftPct = 0.0D;
    private static double dragKfFlightWidthPct = 100.0D;
    private static double dragKfDurationSec = 20.0D;
    private static int dragKfClipStartTick = 0;
    private static double dragKfMinT = 0.0D;
    private static double dragKfMaxT = 1.0D;
    private static double dragKfStartT = 0.0D;
    private static double dragKfPendingT = -1.0D;

    private AuiDirectorEditorBridge() {
    }

    public static boolean isAvailable() {
        ensureApiResolved();
        return apiAvailable;
    }

    public static boolean isOpen() {
        Minecraft mc = Minecraft.getInstance();
        return activeScreen != null && mc.screen == activeScreen;
    }

    public static void open() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || !StageWorlds.isStageLevel(mc.level)
                || ClientStageSession.active() == null) {
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal("请先进入一个 Dynamic Stage 关卡后再打开导演工作台。"), false);
            }
            return;
        }
        ensureApiResolved();
        if (!apiAvailable) {
            mc.player.displayClientMessage(Component.literal(
                    "未检测到 ApricityUI (AUI)，无法打开多轨导演工作台。仍可使用 /dstage director 指令与 3D 抓点模式。"), false);
            return;
        }
        ClientDirectorPreview.setGizmoActive(false);
        StudioCameraController.activateFromCurrentCamera();
        DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.requestState());
        try {
            Object screenObj = screenCtor.newInstance(TEMPLATE_PATH);
            setPauseGame.invoke(screenObj, false);
            setShowDefaultBackground.invoke(screenObj, false);
            activeScreen = (Screen) screenObj;
            boundDocument = null;
            boundGeneration = Long.MIN_VALUE;
            renderedRevision = Long.MIN_VALUE;
            scrubbingSlider = false;
            mc.setScreen(activeScreen);
            syncIfOpen();
        } catch (Exception e) {
            LOGGER.error("Failed to open AUI Director Studio", e);
            mc.player.displayClientMessage(Component.literal("打开 AUI 导演工作台失败: " + e.getMessage()), false);
            activeScreen = null;
        }
    }

    public static void close() {
        Minecraft mc = Minecraft.getInstance();
        if (activeScreen != null && mc.screen == activeScreen) {
            mc.setScreen(null);
        }
        resetBinding();
    }

    public static void tick() {
        Minecraft mc = Minecraft.getInstance();
        if (activeScreen == null) {
            return;
        }
        if (mc.screen != activeScreen || mc.level == null || !StageWorlds.isStageLevel(mc.level)) {
            resetBinding();
            return;
        }
        syncIfOpen();
    }

    private static void resetBinding() {
        activeScreen = null;
        boundDocument = null;
        boundGeneration = Long.MIN_VALUE;
        renderedRevision = Long.MIN_VALUE;
        lastRenderedTick = -1;
        StudioCameraController.deactivate();
        DirectorGizmoController.clearTransient();
        clipDragMode = ClipDragMode.NONE;
        dragClipId = null;
        dragClipEl = null;
        dragLaneEl = null;
        dragPendingValue = -1.0D;
        draggingKeyframeNode = false;
        dragKfClipId = null;
        dragKfIndex = -1;
        dragKfMarkerEl = null;
        dragKfLaneEl = null;
        dragKfPendingT = -1.0D;
        scrubbingTimelineLane = false;
        scrubLaneEl = null;
        scrubPendingTick = -1;
        if (scrubbingSlider) {
            scrubbingSlider = false;
            ClientDirectorPreview.setLocalScrubTick(null);
        }
    }

    /**
     * Exact check against ApricityUI's own document CSS pixel space so TopBar / Right Inspector /
     * Bottom Timeline (and any open dropdown/popup element) remain clickable while the transparent
     * center viewport handles 3D controls.
     *
     * <p>Note: {@code MouseHandlerMixin} passes raw GLFW screen coordinates, whereas ApricityUI's
     * {@code Document.screenToDocumentPosition} expects Minecraft GUI-scaled coordinates (matching
     * {@code MouseCoordinates.toGui}). Converting raw → GUI first prevents the ~3× coordinate skew
     * that otherwise swallowed clicks on the TopBar left half.</p>
     */
    public static boolean isInOpenViewport(double rawX, double rawY) {
        if (!isOpen()) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        int screenW = Math.max(1, mc.getWindow().getScreenWidth());
        int screenH = Math.max(1, mc.getWindow().getScreenHeight());
        int guiW = Math.max(1, mc.getWindow().getGuiScaledWidth());
        int guiH = Math.max(1, mc.getWindow().getGuiScaledHeight());
        double guiX = rawToGuiCoord(rawX, screenW, guiW);
        double guiY = rawToGuiCoord(rawY, screenH, guiH);
        try {
            Object doc = boundDocument != null ? boundDocument : getLinkedDocument.invoke(activeScreen);
            if (doc != null && docGetViewportSize != null && docScreenToDocPos != null && posCtor != null) {
                Object size = docGetViewportSize.invoke(doc);
                Object docPos = docScreenToDocPos.invoke(doc, posCtor.newInstance(guiX, guiY));
                if (size != null && docPos != null) {
                    double w = (double) sizeWidth.invoke(size);
                    double h = (double) sizeHeight.invoke(size);
                    double dx = posXField.getDouble(docPos);
                    double dy = posYField.getDouble(docPos);
                    if (!isDocPosInOpenViewport(dx, dy, w, h)) {
                        return false;
                    }
                    if (docHitTest != null && elTagNameField != null) {
                        Object hit = docHitTest.invoke(doc, docPos);
                        if (hit != null) {
                            Object tag = elTagNameField.get(hit);
                            if (tag instanceof String tagName && !isTransparentRootTag(tagName)) {
                                return false;
                            }
                        }
                    }
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return isDocPosInOpenViewport(rawX, rawY, screenW, screenH);
    }

    static double rawToGuiCoord(double rawCoord, int screenDim, int guiDim) {
        if (!Double.isFinite(rawCoord)) {
            return 0.0D;
        }
        if (screenDim <= 0 || guiDim <= 0) {
            return rawCoord;
        }
        return rawCoord * guiDim / (double) screenDim;
    }

    static boolean isDocPosInOpenViewport(double docX, double docY, double viewportW, double viewportH) {
        return isDocPosInOpenViewport(docX, docY, viewportW, viewportH, currentTimelineDockHeight);
    }

    static boolean isDocPosInOpenViewport(double docX, double docY, double viewportW, double viewportH,
                                          double dockHeight) {
        return docY > 46.0D && docX < (viewportW - 362.0D) && docY < (viewportH - (dockHeight + 10.0D));
    }

    private static boolean isTransparentRootTag(String tagName) {
        String lower = tagName.toLowerCase(Locale.ROOT);
        return "body".equals(lower) || "html".equals(lower);
    }

    private static void syncIfOpen() {
        if (activeScreen == null) {
            return;
        }
        try {
            Object doc = getLinkedDocument.invoke(activeScreen);
            if (doc == null) {
                return;
            }
            long gen = (long) docGetRefreshGeneration.invoke(doc);
            if (doc != boundDocument || gen != boundGeneration) {
                boundDocument = doc;
                boundGeneration = gen;
                renderedRevision = Long.MIN_VALUE;
                bindStaticListeners(doc);
            }
            long rev = ClientDirectorPreview.revision();
            if (rev != renderedRevision) {
                renderedRevision = rev;
                hydrateAll(doc);
            }
            updatePlayheadOnly(doc);
        } catch (Exception e) {
            LOGGER.warn("AUI Director Studio sync error: {}", e.getMessage());
        }
    }

    private static void bindStaticListeners(Object doc) throws Exception {
        // Transport & topbar buttons
        onClick(doc, "btn-play", () -> playFromCurrentCursor(doc, false));
        onClick(doc, "btn-pause", () -> sendTransport(StageDirectorActionPacket.TransportOp.PAUSE, "", 0));
        onClick(doc, "btn-restart", () -> sendTransport(StageDirectorActionPacket.TransportOp.RESTART, "", 0));
        onClick(doc, "btn-play-here", () -> {
            StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
            String segId = seg == null ? "" : seg.id();
            int tick = ClientDirectorPreview.displayTick();
            scrubbingSlider = false;
            ClientDirectorPreview.setLocalScrubTick(null);
            sendTransport(StageDirectorActionPacket.TransportOp.PLAY_FROM_HERE, segId, tick);
            close();
        });
        onClick(doc, "btn-gizmo", () -> {
            close();
            ClientDirectorPreview.setGizmoActive(true);
        });
        onClick(doc, "btn-close", AuiDirectorEditorBridge::close);
        onClick(doc, "btn-add-seg", () -> addNewSegment(doc));
        onClick(doc, "btn-del-seg", () -> deleteCurrentSegment(doc));

        // Inspector tabs
        onClick(doc, "tab-point", () -> switchTabSafe(doc, "point"));
        onClick(doc, "tab-flight", () -> switchTabSafe(doc, "flight"));
        onClick(doc, "tab-effect", () -> switchTabSafe(doc, "effect"));
        onClick(doc, "tab-music", () -> switchTabSafe(doc, "music"));
        onClick(doc, "tab-stage", () -> switchTabSafe(doc, "stage"));

        // Step buttons, zoom/pan controls & inline segment duration
        onClick(doc, "btn-step-m20", () -> stepScrub(-20));
        onClick(doc, "btn-step-m5", () -> stepScrub(-5));
        onClick(doc, "btn-step-p5", () -> stepScrub(5));
        onClick(doc, "btn-step-p20", () -> stepScrub(20));
        AuiDomAdapter.bindAutoApply(doc, "tb-seg-sec", () -> applyTimelineSegmentSeconds(doc));
        onClick(doc, "btn-zoom-in", () -> zoomTimelineAroundPlayhead(doc, 0.68D));
        onClick(doc, "btn-zoom-out", () -> zoomTimelineAroundPlayhead(doc, 1.45D));
        onClick(doc, "btn-zoom-fit", () -> {
            VIEWPORT.fitAll();
            refreshTimelineOnly(doc);
            setStatusSafe(doc, "时间轴已重置为全幕视图 (100%)");
        });
        Object panSlider = byId(doc, "timeline-pan");
        if (panSlider != null) {
            Runnable onPan = () -> {
                double frac = Math.max(0.0D, Math.min(1.0D, parseDoubleSafe(getValue(panSlider), 0.0D) / 1000.0D));
                VIEWPORT.setPanFraction(frac);
                refreshTimelineOnly(doc);
            };
            onEvent(panSlider, "input", onPan);
            onEvent(panSlider, "change", onPan);
        }
        for (String trackKey : ALL_TRACKS) {
            onClick(doc, "trk-toggle-" + trackKey, () -> toggleTrackVisibility(doc, trackKey));
        }
        onClick(doc, "btn-tb-paste", () -> performPaste(doc));
        // Unified track-header '+' add-node buttons across tracks
        onClick(doc, "btn-trk-add-flight", () -> {
            switchTabSafe(doc, "flight");
            AuiFlightPanelController.quickAddOnFlightTrack(doc);
        });
        onClick(doc, "btn-trk-add-effects", () -> {
            switchTabSafe(doc, "effect");
            AuiFlightPanelController.quickAddBlurLayer(doc);
        });
        onClick(doc, "btn-trk-add-music", () -> {
            switchTabSafe(doc, "music");
            StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
            if (seg != null && seg.music() == null) {
                setValForce(doc, "mu-cue", "stage_bgm");
                saveMusicForm(doc, false);
            }
        });
        onClick(doc, "btn-trk-add-spawns", () -> {
            switchTabSafe(doc, "point");
            createPointAtCursorCenter(doc, null);
        });
        onClick(doc, "btn-trk-add-scripts", () -> {
            switchTabSafe(doc, "point");
            createScriptCueAtPlayhead(doc);
        });
        onClick(doc, "btn-trk-add-scale", () -> {
            switchTabSafe(doc, "stage");
            addScaleKeyAtPlayhead(doc, false);
        });
        onClick(doc, "btn-trk-add-boundary", () -> {
            switchTabSafe(doc, "stage");
            addBoundaryKeyAtPlayhead(doc);
        });

        // Document-level pointer handlers (timeline pan/scrub, clip move/resize, keyframe drag) & shortcuts
        if (docAddEventListener != null) {
            if (mouseEventClientXField != null) {
                Consumer<Object> moveListener = ev -> {
                    handleTimelinePanMove(doc, ev);
                    handleTimelineLaneScrubMove(doc, ev);
                    handleKeyframeDragMove(doc, ev);
                    handleClipDragMove(doc, ev);
                };
                Consumer<Object> upListener = ev -> {
                    panningTimeline = false;
                    panRefLaneEl = null;
                    handleTimelineLaneScrubCommit(doc);
                    handleKeyframeDragCommit(doc);
                    handleClipDragCommit(doc);
                };
                docAddEventListener.invoke(doc, "mousemove", moveListener);
                docAddEventListener.invoke(doc, "mouseup", upListener);
            }
            if (keyEventKeyCodeField != null) {
                Consumer<Object> keyListener = ev -> handleStudioKeyDown(doc, ev);
                docAddEventListener.invoke(doc, "keydown", keyListener);
            }
        }

        // Wheel zoom (Ctrl+Wheel anywhere on dock, or bare Wheel on ruler) & Shift+Wheel horizontal pan
        Object timelineDockEl = byId(doc, "timeline-dock");
        Object rulerEl = byId(doc, "timeline-ruler");
        if (timelineDockEl != null) {
            onEventWithArg(timelineDockEl, "wheel", ev -> handleTimelineWheel(doc, rulerEl, ev));
        }

        // Direct timeline playhead scrubbing (left click) & horizontal pan (middle drag) on ruler & lanes
        if (rulerEl != null) {
            onEventWithArg(rulerEl, "mousedown", ev -> {
                if (AuiDomAdapter.mouseButton(ev) == 1) {
                    beginTimelinePan(rulerEl, ev);
                } else {
                    beginTimelineLaneScrub(doc, rulerEl, ev, false);
                }
            });
        }
        for (String trackKey : ALL_TRACKS) {
            Object laneEl = byId(doc, "track-" + trackKey);
            if (laneEl != null) {
                onEventWithArg(laneEl, "mousedown", ev -> {
                    if (AuiDomAdapter.mouseButton(ev) == 1) {
                        beginTimelinePan(laneEl, ev);
                    } else {
                        beginTimelineLaneScrub(doc, laneEl, ev, true);
                    }
                });
            }
        }

        // Point inspector actions + auto-apply with Undo
        onClick(doc, "btn-pt-new", () -> createPointAtCursorCenter(doc, null));
        onClick(doc, "btn-pt-del", () -> deleteSelectedPoint(doc));
        onClick(doc, "btn-pt-here", () -> {
            fillReferenceCoordsIntoPointForm(doc);
            if (ClientDirectorPreview.selectedEvent() != null) savePointForm(doc);
        });
        onClick(doc, "btn-pt-snap-tick", () -> {
            setValForce(doc, "pt-tick", String.valueOf(ClientDirectorPreview.displayTick()));
            if (ClientDirectorPreview.selectedEvent() != null) savePointForm(doc);
        });
        onClick(doc, "btn-pt-save", () -> savePointForm(doc));
        AuiDomAdapter.bindAutoApplyAll(doc, () -> {
            if (ClientDirectorPreview.selectedEvent() != null) savePointForm(doc);
        }, "pt-kind", "pt-tick", "pt-repeat", "pt-interval", "pt-x", "pt-y", "pt-z",
                "pt-yaw", "pt-pitch", "pt-role", "pt-entity", "pt-cue", "pt-payload", "pt-cmd");

        // Dynamic SPI quick-add cue preset buttons (e.g. YH wave spell preset, zero mod coupling in dstage)
        Object presetBar = byId(doc, "pt-preset-bar");
        if (presetBar != null) {
            clearChildren(presetBar);
            for (StageDirectorPreviewSpi.CuePreset preset : StageDirectorPreviewSpi.cuePresets()) {
                Object btn = createEl(doc, "button");
                setAttr(btn, "type", "button");
                setAttr(btn, "class", "btn btn-accent");
                setTextEl(btn, "+ " + preset.label());
                onEvent(btn, "click", () -> createPointAtCursorCenter(doc, preset));
                append(presetBar, btn);
            }
        }

        // Flight & CMDCam inspector (owned by AuiFlightPanelController)
        AuiFlightPanelController.bind(doc);

        // Music inspector actions + auto-apply with Undo
        onClick(doc, "btn-mu-save", () -> saveMusicForm(doc, false));
        onClick(doc, "btn-mu-clear", () -> saveMusicForm(doc, true));
        AuiDomAdapter.bindAutoApplyAll(doc, () -> saveMusicForm(doc, false),
                "mu-cue", "mu-ambient", "mu-combat", "mu-rank", "mu-ttl", "mu-fade", "mu-switch");

        // Segment, Automation Keyframes, Boundary & Stage inspector actions + auto-apply with Undo
        onClick(doc, "btn-seg-save", () -> saveSegmentForm(doc));
        onClick(doc, "btn-seg-del", () -> deleteCurrentSegment(doc));
        AuiDomAdapter.bindAutoApplyAll(doc, () -> saveSegmentForm(doc),
                "seg-name", "seg-dur", "seg-adv", "seg-timeout", "seg-next", "seg-move-scale");

        onClick(doc, "btn-sk-add", () -> addScaleKeyAtPlayhead(doc, false));
        onClick(doc, "btn-sk-save", () -> saveScaleKeyForm(doc));
        onClick(doc, "btn-sk-del", () -> deleteSelectedScaleKey(doc));
        AuiDomAdapter.bindAutoApplyAll(doc, () -> {
            if (ClientDirectorPreview.selectedScaleKey() != null) saveScaleKeyForm(doc);
        }, "sk-tick", "sk-val", "sk-ease");

        onClick(doc, "btn-bd-square", () -> applyBoundaryPreset(doc, 60, 60, 18, "方阵"));
        onClick(doc, "btn-bd-corridor", () -> applyBoundaryPreset(doc, 32, 96, 20, "长廊"));
        onClick(doc, "btn-bd-tower", () -> applyBoundaryPreset(doc, 48, 48, 48, "高空"));
        onClick(doc, "btn-bd-boss", () -> applyBoundaryPreset(doc, 96, 96, 32, "Boss场"));
        onClick(doc, "btn-bd-save", () -> saveBoundaryForm(doc));
        AuiDomAdapter.bindAutoApplyAll(doc, () -> saveBoundaryForm(doc),
                "bd-w", "bd-d", "bd-h", "bd-color", "bd-barrier", "bd-confine");

        onClick(doc, "btn-bk-add", () -> addBoundaryKeyAtPlayhead(doc));
        onClick(doc, "btn-bk-save", () -> saveBoundaryKeyForm(doc));
        onClick(doc, "btn-bk-del", () -> deleteSelectedBoundaryKey(doc));
        AuiDomAdapter.bindAutoApplyAll(doc, () -> {
            if (ClientDirectorPreview.selectedBoundaryKey() != null) saveBoundaryKeyForm(doc);
        }, "bk-tick", "bk-ease");

        onClick(doc, "btn-sc-save", () -> saveSceneForm(doc));
        AuiDomAdapter.bindAutoApplyAll(doc, () -> saveSceneForm(doc),
                "sc-ax", "sc-ay", "sc-az", "sc-move-scale", "sc-blur", "sc-time", "sc-sky");

        switchTab(doc, activeTab);
    }

    private static void hydrateAll(Object doc) throws Exception {
        StageDirectorStatePacket state = ClientDirectorPreview.current();
        if (state == null || !state.enabled()) {
            setText(doc, "stage-badge", "等待服务端同步...");
            return;
        }
        setText(doc, "stage-badge", "Stage: " + state.stageId());
        StageDirectorSpec spec = ClientDirectorPreview.spec();
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();

        // Segment tabs (compact labels, zero scrollbar clipping)
        Object segTabs = byId(doc, "seg-tabs");
        if (segTabs != null) {
            clearChildren(segTabs);
            int idx = 0;
            for (StageDirectorSpec.Segment s : spec.segments()) {
                Object btn = createEl(doc, "button");
                setAttr(btn, "type", "button");
                boolean isCur = seg != null && seg.id().equals(s.id());
                setAttr(btn, "class", isCur ? "btn btn-tab-active" : "btn");
                String rawLabel = s.name().isEmpty() ? s.id() : s.name();
                if (rawLabel.length() > 9) {
                    rawLabel = rawLabel.substring(0, 8) + "…";
                }
                setTextEl(btn, rawLabel);
                String targetId = s.id();
                onEvent(btn, "click", () -> sendTransport(StageDirectorActionPacket.TransportOp.JUMP, targetId, 0));
                append(segTabs, btn);
                idx++;
            }
        }

        // Library flights dropdown
        Object libSelect = byId(doc, "fl-library");
        if (libSelect != null) {
            clearChildren(libSelect);
            if (state.libraryFlights().isEmpty()) {
                Object opt = createEl(doc, "option");
                setAttr(opt, "value", "");
                setTextEl(opt, "(无全局 Flight)");
                append(libSelect, opt);
            } else {
                for (String name : state.libraryFlights()) {
                    Object opt = createEl(doc, "option");
                    setAttr(opt, "value", name);
                    setTextEl(opt, name);
                    append(libSelect, opt);
                }
            }
        }

        // Boundary & Scene fields
        setVal(doc, "bd-w", String.valueOf(state.boundaryWidth()));
        setVal(doc, "bd-d", String.valueOf(state.boundaryDepth()));
        setVal(doc, "bd-h", String.valueOf(state.boundaryHeight()));
        setVal(doc, "bd-color", state.boundaryColor() < 0
                ? "client" : String.format(Locale.ROOT, "%06X", state.boundaryColor() & 0xFFFFFF));
        setVal(doc, "bd-barrier", state.boundaryBarrier() ? "true" : "false");
        setVal(doc, "bd-confine", state.confineEntities() ? "true" : "false");

        setText(doc, "sc-pack", "LOD 包: " + state.lodPackId());
        setVal(doc, "sc-ax", String.valueOf(state.lodAnchor().getX()));
        setVal(doc, "sc-ay", String.valueOf(state.lodAnchor().getY()));
        setVal(doc, "sc-az", String.valueOf(state.lodAnchor().getZ()));
        setVal(doc, "sc-move-scale", formatDecimal(state.lodMovementScale()));
        setVal(doc, "sc-blur", formatDecimal(state.lodBlurRadius()));
        setVal(doc, "sc-sky", state.skyMode().name());
        setVal(doc, "sc-time", String.valueOf(state.dayTime()));

        if (seg == null) {
            hydrateEmptyTracks(doc);
            hydrateStageLevelTracks(doc, state);
            updateTrackVisibility(doc, false, false, false, false, false, false, true, true);
            setVal(doc, "tb-move-scale", formatDecimal(state.lodMovementScale()));
            setVal(doc, "seg-move-scale", "");
            AuiFlightPanelController.hydrate(doc, null);
            hydratePointForm(doc, null);
            setStatus(doc, "当前模板尚无幕：点击顶部「+ 新增幕」，或直接新建点位/镜头自动创建第 1 幕");
            return;
        }

        // Segment form & inline timeline duration / LOD movement scale
        setVal(doc, "seg-name", seg.name());
        setVal(doc, "seg-dur", String.valueOf(seg.durationTicks()));
        setVal(doc, "tb-seg-sec", formatDecimal(seg.durationTicks() / 20.0D));
        float effectiveScale = seg.lodMovementScale() != null ? seg.lodMovementScale() : state.lodMovementScale();
        setVal(doc, "tb-move-scale", formatDecimal(effectiveScale));
        setVal(doc, "seg-move-scale", seg.lodMovementScale() == null ? "" : formatDecimal(seg.lodMovementScale()));
        setVal(doc, "seg-adv", seg.advance().name().toLowerCase(Locale.ROOT));
        setVal(doc, "seg-timeout", String.valueOf(seg.advanceTimeoutTicks()));
        hydrateNextSegmentDropdown(doc, spec, seg);

        // Flight, Effects & Automation forms
        AuiFlightPanelController.hydrate(doc, seg);
        hydrateStageAutomationForms(doc, state, seg);

        // Music form
        StageDirectorSpec.MusicSpec mu = seg.music();
        setVal(doc, "mu-cue", mu == null ? "" : mu.cue());
        setVal(doc, "mu-ambient", mu == null ? "" : mu.ambientQuery());
        setVal(doc, "mu-combat", mu == null ? "" : mu.combatQuery());
        setVal(doc, "mu-rank", mu == null ? "60" : String.valueOf(mu.rank()));
        setVal(doc, "mu-ttl", mu == null ? "15000" : String.valueOf(mu.ttlMs()));
        setVal(doc, "mu-fade", mu == null ? "800" : String.valueOf(mu.fadeMs()));
        setVal(doc, "mu-switch", mu == null || mu.switchOnChange() ? "true" : "false");

        // Selected point form
        StageDirectorSpec.EventSpec sel = ClientDirectorPreview.selectedEvent();
        if (sel == null && !seg.events().isEmpty()) {
            sel = seg.events().get(0);
            ClientDirectorPreview.selectEvent(sel.id());
        }
        hydratePointForm(doc, sel);

        // Timeline viewport, adaptive ruler & configurable tracks
        int axisMax = timelineDuration(seg);
        VIEWPORT.setTotalTicks(axisMax);
        hydrateTimelineRuler(doc);
        hydrateTracks(doc, state, seg, axisMax);
        updateZoomUi(doc);
    }

    private static void hydratePointForm(Object doc, @Nullable StageDirectorSpec.EventSpec ev) throws Exception {
        if (ev == null) {
            setVal(doc, "pt-id", "");
            setVal(doc, "pt-kind", "spawn_entity");
            setVal(doc, "pt-tick", "0");
            setVal(doc, "pt-repeat", "1");
            setVal(doc, "pt-interval", "0");
            setVal(doc, "pt-x", "0");
            setVal(doc, "pt-y", "8");
            setVal(doc, "pt-z", "12");
            setVal(doc, "pt-yaw", "180");
            setVal(doc, "pt-pitch", "0");
            setVal(doc, "pt-role", "mob");
            setVal(doc, "pt-entity", "minecraft:allay");
            setVal(doc, "pt-cue", "");
            setVal(doc, "pt-payload", "{}");
            setVal(doc, "pt-cmd", "");
            return;
        }
        setVal(doc, "pt-id", ev.id());
        setVal(doc, "pt-kind", ev.kind().name().toLowerCase(Locale.ROOT));
        setVal(doc, "pt-tick", String.valueOf(ev.atTick()));
        setVal(doc, "pt-repeat", String.valueOf(ev.repeatCount()));
        setVal(doc, "pt-interval", String.valueOf(ev.repeatIntervalTicks()));
        setVal(doc, "pt-x", formatDecimal(ev.pos().x));
        setVal(doc, "pt-y", formatDecimal(ev.pos().y));
        setVal(doc, "pt-z", formatDecimal(ev.pos().z));
        setVal(doc, "pt-yaw", formatDecimal(ev.yaw()));
        setVal(doc, "pt-pitch", formatDecimal(ev.pitch()));
        setVal(doc, "pt-role", ev.role().name().toLowerCase(Locale.ROOT));
        setVal(doc, "pt-entity", ev.entityType());
        setVal(doc, "pt-cue", ev.cueId());
        setVal(doc, "pt-payload", ev.payloadJson());
        setVal(doc, "pt-cmd", ev.command());
    }

    private static void hydrateTimelineRuler(Object doc) throws Exception {
        Object ruler = byId(doc, "timeline-ruler");
        if (ruler == null) return;
        clearChildren(ruler);
        int step = VIEWPORT.chooseRulerStep(8);
        int firstMark = (int) (Math.floor(VIEWPORT.viewStartTick() / step) * step);
        int endMark = (int) Math.ceil(VIEWPORT.viewEndTick());
        for (int tick = Math.max(0, firstMark); tick <= endMark && tick <= VIEWPORT.totalTicks(); tick += step) {
            double pct = VIEWPORT.tickToPercent(tick);
            if (pct < -1.0D || pct > 98.5D) continue;
            Object mark = createEl(doc, "div");
            setAttr(mark, "class", "ruler-mark");
            setTextEl(mark, formatDecimal(tick / 20.0D) + "s (" + tick + "t)");
            setInlineStyle(mark, "left", String.format(Locale.ROOT, "%.2f%%", Math.max(0.0D, pct)));
            append(ruler, mark);
        }
    }

    private static void updateZoomUi(Object doc) {
        try {
            setText(doc, "zoom-readout", Math.round(VIEWPORT.zoomLevel() * 100.0D) + "%");
            Object pan = byId(doc, "timeline-pan");
            if (pan != null && !AuiDomAdapter.isFocused(doc, pan)) {
                elSetValue.invoke(pan, String.valueOf((int) Math.round(VIEWPORT.panFraction() * 1000.0D)));
            }
        } catch (Throwable ignored) {
        }
    }

    /** Lightweight timeline-only refresh used on zoom/pan without touching right-side inspector forms. */
    private static void refreshTimelineOnly(Object doc) {
        try {
            StageDirectorStatePacket state = ClientDirectorPreview.current();
            StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
            if (state == null || !state.enabled() || seg == null) return;
            int axisMax = timelineDuration(seg);
            VIEWPORT.setTotalTicks(axisMax);
            hydrateTimelineRuler(doc);
            hydrateTracks(doc, state, seg, axisMax);
            lastRenderedTick = -1;
            updatePlayheadOnly(doc);
            updateZoomUi(doc);
        } catch (Exception e) {
            LOGGER.debug("Timeline refresh failed: {}", e.getMessage());
        }
    }

    private static void zoomTimelineAroundPlayhead(Object doc, double spanFactor) {
        int tick = ClientDirectorPreview.displayTick();
        double anchorFrac = VIEWPORT.isPointVisible(tick)
                ? Math.max(0.0D, Math.min(1.0D, VIEWPORT.tickToPercent(tick) / 100.0D))
                : 0.5D;
        VIEWPORT.zoomAroundFraction(anchorFrac, spanFactor);
        refreshTimelineOnly(doc);
        setStatusSafe(doc, String.format(Locale.ROOT,
                "时间轴缩放: %d%% (视窗 %.1fs ~ %.1fs)",
                Math.round(VIEWPORT.zoomLevel() * 100.0D),
                VIEWPORT.viewStartTick() / 20.0D, VIEWPORT.viewEndTick() / 20.0D));
    }

    private static void handleTimelineWheel(Object doc, @Nullable Object rulerEl, Object wheelEvent) {
        double dy = AuiDomAdapter.wheelDeltaY(wheelEvent);
        if (Math.abs(dy) < 1e-6D) return;
        boolean ctrl = AuiDomAdapter.mouseCtrl(wheelEvent) || Screen.hasControlDown();
        boolean shift = AuiDomAdapter.mouseShift(wheelEvent) || Screen.hasShiftDown();
        Object target = AuiDomAdapter.eventTarget(wheelEvent);
        boolean onRuler = rulerEl != null && target == rulerEl;
        if (ctrl || onRuler) {
            AuiDomAdapter.preventDefault(wheelEvent);
            AuiDomAdapter.Rect rect = AuiDomAdapter.boundingRect(rulerEl != null ? rulerEl : AuiDomAdapter.byId(doc, "track-flight"));
            double clientX = AuiDomAdapter.clientX(wheelEvent);
            double frac = (rect != null && Double.isFinite(clientX)) ? rect.fractionX(clientX) : 0.5D;
            VIEWPORT.zoomAroundFraction(frac, dy > 0.0D ? 1.25D : 0.80D);
            refreshTimelineOnly(doc);
            setStatusSafe(doc, String.format(Locale.ROOT,
                    "时间轴缩放: %d%% (视窗 %.1fs ~ %.1fs)",
                    Math.round(VIEWPORT.zoomLevel() * 100.0D),
                    VIEWPORT.viewStartTick() / 20.0D, VIEWPORT.viewEndTick() / 20.0D));
        } else if (shift && VIEWPORT.isZoomed()) {
            AuiDomAdapter.preventDefault(wheelEvent);
            VIEWPORT.panByTicks((dy > 0.0D ? 1.0D : -1.0D) * VIEWPORT.viewSpanTicks() * 0.16D);
            refreshTimelineOnly(doc);
        }
    }

    private static void beginTimelinePan(Object laneEl, Object mouseEvent) {
        if (!VIEWPORT.isZoomed()) return;
        double cx = AuiDomAdapter.clientX(mouseEvent);
        if (!Double.isFinite(cx)) return;
        panningTimeline = true;
        panStartClientX = cx;
        panStartViewTick = VIEWPORT.viewStartTick();
        panRefLaneEl = laneEl;
    }

    private static void handleTimelinePanMove(Object doc, Object mouseEvent) {
        if (!panningTimeline || panRefLaneEl == null) return;
        double cx = AuiDomAdapter.clientX(mouseEvent);
        AuiDomAdapter.Rect rect = AuiDomAdapter.boundingRect(panRefLaneEl);
        if (!Double.isFinite(cx) || rect == null || rect.width() < 20.0D) return;
        double deltaFrac = (panStartClientX - cx) / rect.width();
        double targetStart = panStartViewTick + deltaFrac * VIEWPORT.viewSpanTicks();
        double maxStart = Math.max(0.0D, VIEWPORT.totalTicks() - VIEWPORT.viewSpanTicks());
        VIEWPORT.setPanFraction(maxStart <= 0.5D ? 0.0D : (targetStart / maxStart));
        refreshTimelineOnly(doc);
    }

    private static void hydrateEmptyTracks(Object doc) throws Exception {
        for (String key : ALL_TRACKS) {
            Object lane = byId(doc, "track-" + key);
            if (lane != null) clearChildren(lane);
        }
    }

    private static void hydrateStageLevelTracks(Object doc, StageDirectorStatePacket state) throws Exception {
        Object boundaryLane = byId(doc, "track-boundary");
        if (boundaryLane != null) {
            String label = String.format(Locale.ROOT, "边界 %d×%d×%d · 空气墙:%s · 限界:%s",
                    state.boundaryWidth(), state.boundaryDepth(), state.boundaryHeight(),
                    state.boundaryBarrier() ? "开" : "关",
                    state.confineEntities() ? "开" : "关");
            Object clip = createClip(doc, label, "clip clip-boundary", 0.0D, 100.0D);
            onEvent(clip, "click", () -> {
                clearFocusedInput(doc);
                switchTabSafe(doc, "stage");
            });
            append(boundaryLane, clip);
        }

        Object backdropLane = byId(doc, "track-backdrop");
        if (backdropLane != null) {
            String label = String.format(Locale.ROOT, "天空:%s · 时间:%d · 锚点(%d,%d,%d) · 模糊:%s",
                    state.skyMode().name().toLowerCase(Locale.ROOT),
                    state.dayTime(),
                    state.lodAnchor().getX(), state.lodAnchor().getY(), state.lodAnchor().getZ(),
                    formatDecimal(state.lodBlurRadius()));
            Object clip = createClip(doc, label, "clip clip-backdrop", 0.0D, 100.0D);
            onEvent(clip, "click", () -> {
                clearFocusedInput(doc);
                switchTabSafe(doc, "stage");
            });
            append(backdropLane, clip);
        }
    }

    private static void hydrateTracks(Object doc, StageDirectorStatePacket state,
                                      StageDirectorSpec.Segment seg, int axisMax) throws Exception {
        hydrateEmptyTracks(doc);

        List<StageDirectorSpec.FlightClip> flightClips = seg.flightClips();
        List<StageDirectorSpec.BackdropEffectClip> effects = seg.backdropEffects();
        boolean hasFlight = !flightClips.isEmpty();
        boolean hasEffects = !effects.isEmpty();
        boolean hasMusic = seg.music() != null;
        boolean hasSpawns = false;
        boolean hasScripts = !seg.triggers().isEmpty();
        boolean hasScale = seg.lodMovementScale() != null || !seg.scaleKeys().isEmpty();
        boolean hasBoundaryKeys = !seg.boundaryKeys().isEmpty();

        // Track 1: Multi-Clip LOD Flight — direct geometric 3-zone hit-testing (left trim / middle slide / right trim)
        // plus Premiere-Pro style bottom-edge ◆ diamond keyframe pins for the selected KEYFRAMES clip!
        Object flightLane = byId(doc, "track-flight");
        StageDirectorSpec.FlightClip selFlightClip = ClientDirectorPreview.selectedFlightClip();
        String selFlightId = selFlightClip != null ? selFlightClip.id() : null;
        if (flightLane != null) {
            for (int cIdx = 0; cIdx < flightClips.size(); cIdx++) {
                StageDirectorSpec.FlightClip fc = flightClips.get(cIdx);
                StageDirectorSpec.FlightRef fl = fc.flight();
                int nextClipStart = (cIdx + 1 < flightClips.size()) ? flightClips.get(cIdx + 1).atTick() : axisMax;
                int spanTicks = fc.durationTicksOrDefault(Math.max(40, nextClipStart - fc.atTick()));
                int endTick = fc.atTick() + spanTicks;
                if (!VIEWPORT.isRangeVisible(fc.atTick(), endTick)) {
                    continue;
                }
                double rawLeftPct = VIEWPORT.tickToPercent(fc.atTick());
                double rawRightPct = VIEWPORT.tickToPercent(endTick);
                double leftPct = Math.max(0.0D, Math.min(98.4D, rawLeftPct));
                double rightPct = Math.max(leftPct + 1.6D, Math.min(100.0D, rawRightPct));
                double widthPct = Math.max(1.6D, rightPct - leftPct);

                String label = switch (fl.kind()) {
                    case PRESET -> fc.id() + " 预设:" + fl.preset().preset().serializedName()
                            + " (" + formatDecimal(fl.preset().durationSec()) + "s)";
                    case KEYFRAMES -> fc.id() + " CMDCam:" + fl.keyframes().points().size() + "帧 ("
                            + formatDecimal(fl.keyframes().durationSec()) + "s)";
                    case LIBRARY -> fc.id() + " 库:" + fl.flightName();
                    case CLEAR -> fc.id() + " 停止镜头";
                };
                boolean isSelClip = fc.id().equals(selFlightId) || AuiDirectorHistory.isFlightClipSelected(fc.id());
                String cls = isSelClip ? "clip clip-flight clip-selected" : "clip clip-flight";
                Object clipEl = createClip(doc, label, cls, leftPct, widthPct);
                String capturedClipId = fc.id();
                Object capturedClipEl = clipEl;
                Object capturedLane = flightLane;
                int capturedAxisMax = axisMax;
                int capturedStartTick = fc.atTick();
                int capturedSpanTicks = spanTicks;
                boolean canTrimLeft = rawLeftPct >= -0.5D;
                boolean resizable = ((fl.kind() == StageDirectorSpec.FlightRef.Kind.PRESET && fl.preset() != null)
                        || (fl.kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES && fl.keyframes() != null))
                        && rawRightPct <= 100.5D;

                // Pure visual left/right trim edge bars (only shown when wide enough to trim cleanly)
                boolean showEdgeHandles = widthPct >= 2.8D;
                if (canTrimLeft && showEdgeHandles) {
                    Object leftBar = createEl(doc, "div");
                    setAttr(leftBar, "class", "clip-move-handle");
                    setTextEl(leftBar, "║");
                    append(clipEl, leftBar);
                }
                if (fl.transition() != StageClientScene.Transition.INSTANT && fl.transitionTicks() > 0 && widthPct >= 4.0D) {
                    Object badge = createEl(doc, "div");
                    setAttr(badge, "class", "clip-trans-badge");
                    setTextEl(badge, fl.transition().name().toLowerCase(Locale.ROOT) + " " + fl.transitionTicks() + "t");
                    append(clipEl, badge);
                }
                if (resizable && showEdgeHandles) {
                    Object rightBar = createEl(doc, "div");
                    setAttr(rightBar, "class", "clip-resize-handle");
                    setTextEl(rightBar, "║");
                    append(clipEl, rightBar);
                }

                // Single geometric 3-zone mousedown handler: left edge -> trim start, right edge -> trim end, middle -> slide
                onEventWithArg(clipEl, "mousedown", ev -> {
                    AuiDomAdapter.preventDefault(ev);
                    AuiDomAdapter.clearTextSelections(doc);
                    if (AuiDomAdapter.mouseButton(ev) == 1) {
                        beginTimelinePan(capturedLane, ev);
                        return;
                    }
                    clearFocusedInput(doc);
                    int zone = detectClipZone(capturedClipEl, ev, canTrimLeft, resizable);
                    if (zone < 0) {
                        beginClipEdgeDrag(ClipDragMode.FLIGHT_TRIM_START, capturedClipId, capturedClipEl,
                                capturedLane, capturedAxisMax, capturedStartTick, capturedSpanTicks, ev);
                        setStatusSafe(doc, "拖动左端 ║ 正交裁切镜头段 " + capturedClipId + " 开头（拖中间整体平移）");
                    } else if (zone > 0) {
                        beginClipEdgeDrag(ClipDragMode.FLIGHT_RESIZE, capturedClipId, capturedClipEl,
                                capturedLane, capturedAxisMax, capturedStartTick, capturedSpanTicks, ev);
                        setStatusSafe(doc, "拖动右端 ║ 正交调整镜头段 " + capturedClipId + " 结束点/时长");
                    } else {
                        beginClipBodyDrag(ClipDragMode.FLIGHT_BODY_MOVE, capturedClipId, capturedClipEl,
                                capturedLane, capturedAxisMax, capturedStartTick, capturedSpanTicks, ev);
                    }
                });
                append(flightLane, clipEl);
            }

            // Premiere-Pro style bottom-edge ◆ diamond keyframe pins for the selected KEYFRAMES clip
            if (selFlightClip != null
                    && selFlightClip.flight().kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES
                    && selFlightClip.flight().keyframes() != null) {
                StageFlightKeyframes.PathSpec path = selFlightClip.flight().keyframes();
                double[] resolvedTimes = path.resolvedTimes();
                int selKf = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), path.points().size() - 1);
                java.util.Set<Integer> multiKfs = AuiDirectorHistory.selectedKeyframeIndices();
                int clipStart = selFlightClip.atTick();
                double clipDurTicks = Math.max(1.0D, path.durationSec() * 20.0D);
                String capturedClipId = selFlightClip.id();
                double capturedDurSec = path.durationSec();
                for (int i = 0; i < path.points().size(); i++) {
                    double kfAbsTick = clipStart + resolvedTimes[i] * clipDurTicks;
                    if (!VIEWPORT.isPointVisible(kfAbsTick)) continue;
                    double markerLeftPct = Math.max(0.5D, Math.min(99.5D, VIEWPORT.tickToPercent(kfAbsTick)));
                    Object pin = createEl(doc, "div");
                    boolean kfSelected = (i == selKf) || multiKfs.contains(i);
                    setAttr(pin, "class", kfSelected ? "kf-pin kf-pin-selected" : "kf-pin");
                    setTextEl(pin, "◆");
                    setInlineStyle(pin, "left", String.format(Locale.ROOT, "%.2f%%", markerLeftPct));
                    int kfIdx = i;
                    double startT = resolvedTimes[i];
                    Object capturedPin = pin;
                    onEvent(pin, "mousedown", () -> {
                        clearFocusedInput(doc);
                        draggingKeyframeNode = true;
                        dragKfClipId = capturedClipId;
                        dragKfIndex = kfIdx;
                        dragKfMarkerEl = capturedPin;
                        dragKfLaneEl = flightLane;
                        dragKfDurationSec = capturedDurSec;
                        dragKfClipStartTick = clipStart;
                        dragKfMinT = 0.0D;
                        dragKfMaxT = 1.0D;
                        dragKfStartT = startT;
                        dragKfPendingT = -1.0D;
                        setStatusSafe(doc, "◆ 关键帧 #" + (kfIdx + 1)
                                + " · 左右拖动调时（越过相邻帧自动重排；Ctrl/Shift+点击多选）");
                    });
                    append(flightLane, pin);
                }
            }
        }

        // Track 2: Backdrop Effects / Transitions (Blur, Fade Out, Fade In) — geometric 3-zone hit-testing
        Object effectsLane = byId(doc, "track-effects");
        String selEffectId = ClientDirectorPreview.selectedEffectId();
        if (effectsLane != null) {
            for (StageDirectorSpec.BackdropEffectClip fx : effects) {
                int endTick = fx.atTick() + fx.durationTicks();
                if (!VIEWPORT.isRangeVisible(fx.atTick(), endTick)) continue;
                double rawLeftPct = VIEWPORT.tickToPercent(fx.atTick());
                double rawRightPct = VIEWPORT.tickToPercent(endTick);
                double leftPct = Math.max(0.0D, Math.min(98.4D, rawLeftPct));
                double rightPct = Math.max(leftPct + 1.6D, Math.min(100.0D, rawRightPct));
                double widthPct = Math.max(1.6D, rightPct - leftPct);
                String kindLabel = switch (fx.kind()) {
                    case BLUR -> "模糊 r=" + formatDecimal(fx.blurRadius());
                    case FADE_OUT -> "淡出隐藏";
                    case FADE_IN -> "淡入显示";
                };
                boolean fxPicked = fx.id().equals(selEffectId) || AuiDirectorHistory.isEffectSelected(fx.id());
                String cls = fxPicked ? "clip clip-effect clip-selected" : "clip clip-effect";
                Object fxEl = createClip(doc, fx.id() + " · " + kindLabel + " (" + fx.durationTicks() + "t)", cls, leftPct, widthPct);
                String fxId = fx.id();
                Object capturedFxEl = fxEl;
                Object capturedFxLane = effectsLane;
                int capturedAxisMax = axisMax;
                int capturedStartTick = fx.atTick();
                int capturedDurTicks = fx.durationTicks();
                boolean canTrimLeft = rawLeftPct >= -0.5D;
                boolean canTrimRight = rawRightPct <= 100.5D;

                boolean showEdgeHandles = widthPct >= 2.8D;
                if (canTrimLeft && showEdgeHandles) {
                    Object leftBar = createEl(doc, "div");
                    setAttr(leftBar, "class", "clip-move-handle");
                    setTextEl(leftBar, "║");
                    append(fxEl, leftBar);
                }
                if (canTrimRight && showEdgeHandles) {
                    Object rightBar = createEl(doc, "div");
                    setAttr(rightBar, "class", "clip-resize-handle");
                    setTextEl(rightBar, "║");
                    append(fxEl, rightBar);
                }

                onEventWithArg(fxEl, "mousedown", ev -> {
                    AuiDomAdapter.preventDefault(ev);
                    AuiDomAdapter.clearTextSelections(doc);
                    if (AuiDomAdapter.mouseButton(ev) == 1) {
                        beginTimelinePan(capturedFxLane, ev);
                        return;
                    }
                    clearFocusedInput(doc);
                    int zone = detectClipZone(capturedFxEl, ev, canTrimLeft, canTrimRight);
                    if (zone < 0) {
                        beginClipEdgeDrag(ClipDragMode.EFFECT_TRIM_START, fxId, capturedFxEl,
                                capturedFxLane, capturedAxisMax, capturedStartTick, capturedDurTicks, ev);
                        setStatusSafe(doc, "拖动左端 ║ 裁切过渡层 " + fxId + " 开头（拖中间整体平移）");
                    } else if (zone > 0) {
                        beginClipEdgeDrag(ClipDragMode.EFFECT_RESIZE, fxId, capturedFxEl,
                                capturedFxLane, capturedAxisMax, capturedStartTick, capturedDurTicks, ev);
                        setStatusSafe(doc, "拖动右端 ║ 调整过渡层 " + fxId + " 结束点/时长");
                    } else {
                        beginClipBodyDrag(ClipDragMode.EFFECT_BODY_MOVE, fxId, capturedFxEl,
                                capturedFxLane, capturedAxisMax, capturedStartTick, capturedDurTicks, ev);
                    }
                });
                append(effectsLane, fxEl);
            }
        }

        // Track 3: MBM Music
        Object musicLane = byId(doc, "track-music");
        if (musicLane != null && seg.music() != null) {
            String label = !seg.music().cue().isEmpty() ? "♪ " + seg.music().cue()
                    : "♪ " + seg.music().ambientQuery();
            Object clip = createClip(doc, label, "clip clip-music", 0.0D, 100.0D);
            onEvent(clip, "click", () -> {
                clearFocusedInput(doc);
                switchTabSafe(doc, "music");
            });
            append(musicLane, clip);
        }

        // Track 4 (Spawns & YH Danmaku cues) & Track 5 (Triggers, Commands & other Cues) — true viewport coordinates
        Object spawnsLane = byId(doc, "track-spawns");
        Object scriptsLane = byId(doc, "track-scripts");
        String selectedId = ClientDirectorPreview.selectedEventId();

        for (StageDirectorSpec.EventSpec ev : seg.events()) {
            boolean isSpawnTrack = ev.kind() == StageDirectorSpec.EventSpec.Kind.SPAWN_ENTITY
                    || (ev.kind() == StageDirectorSpec.EventSpec.Kind.CUE && ev.cueId().startsWith("yh:"));
            if (isSpawnTrack) {
                hasSpawns = true;
            } else {
                hasScripts = true;
            }
            int spanTicks = Math.max(20, (ev.endTick() - ev.atTick()) + 20);
            int endTick = ev.atTick() + spanTicks;
            if (!VIEWPORT.isRangeVisible(ev.atTick(), endTick)) continue;
            double rawLeftPct = VIEWPORT.tickToPercent(ev.atTick());
            double rawRightPct = VIEWPORT.tickToPercent(endTick);
            double leftPct = Math.max(0.0D, Math.min(98.5D, rawLeftPct));
            double widthPct = Math.max(1.5D, Math.min(100.0D - leftPct, rawRightPct - leftPct));
            String cls = switch (ev.kind()) {
                case SPAWN_ENTITY -> switch (ev.role()) {
                    case MOB -> "clip clip-mob";
                    case BOSS -> "clip clip-boss";
                    case OBJECTIVE -> "clip clip-objective";
                };
                case CUE -> "clip clip-cue";
                case COMMAND -> "clip clip-cmd";
            };
            if (ev.id().equals(selectedId) || AuiDirectorHistory.isEventSelected(ev.id())) {
                cls += " clip-selected";
            }
            String label = ev.id() + " @" + ev.atTick() + "t";
            Object clip = createClip(doc, label, cls, leftPct, widthPct);
            String eventId = ev.id();
            Object targetLane = isSpawnTrack ? spawnsLane : scriptsLane;
            int evStartTick = ev.atTick();
            if (targetLane != null) {
                onEventWithArg(clip, "mousedown", mouseEv -> {
                    if (AuiDomAdapter.mouseButton(mouseEv) == 1) {
                        beginTimelinePan(targetLane, mouseEv);
                        return;
                    }
                    clearFocusedInput(doc);
                    beginClipBodyDrag(ClipDragMode.EVENT_BODY_MOVE, eventId, clip,
                            targetLane, axisMax, evStartTick, spanTicks, mouseEv);
                });
                append(targetLane, clip);
            }
        }

        if (scriptsLane != null && !seg.triggers().isEmpty()) {
            int idx = 0;
            for (StageDirectorSpec.TriggerSpec tr : seg.triggers()) {
                double leftPct = Math.min(82.0D, idx * 14.0D);
                Object clip = createClip(doc, "触发:" + tr.id(), "clip clip-trigger", leftPct, 13.0D);
                onEvent(clip, "click", () -> {
                    clearFocusedInput(doc);
                    switchTabSafe(doc, "stage");
                });
                append(scriptsLane, clip);
                idx++;
            }
        }

        // Track 6: Per-Segment LOD Movement Scale (with viewport-accurate draggable & multi-selectable curve nodes!)
        Object scaleLane = byId(doc, "track-scale");
        if (scaleLane != null) {
            float effectiveScale = seg.lodMovementScale() != null ? seg.lodMovementScale() : state.lodMovementScale();
            String label = !seg.scaleKeys().isEmpty()
                    ? "移动倍率平滑曲线 (" + seg.scaleKeys().size() + " 节点 · 拖动调时 / Ctrl+点击多选)"
                    : (seg.lodMovementScale() != null
                    ? "本幕移动倍率 ×" + formatDecimal(effectiveScale)
                    : "沿用默认倍率 ×" + formatDecimal(effectiveScale));
            Object clip = createClip(doc, label, "clip clip-scale", 0.0D, 100.0D);
            onEvent(clip, "click", () -> {
                if (clipDragMode == ClipDragMode.NONE) {
                    clearFocusedInput(doc);
                    switchTabSafe(doc, "stage");
                }
            });
            append(scaleLane, clip);
            StageDirectorSpec.ScaleKeyframe selSk = ClientDirectorPreview.selectedScaleKey();
            for (StageDirectorSpec.ScaleKeyframe sk : seg.scaleKeys()) {
                if (!VIEWPORT.isPointVisible(sk.atTick())) continue;
                double markerPct = Math.max(0.8D, Math.min(99.2D, VIEWPORT.tickToPercent(sk.atTick())));
                Object marker = createEl(doc, "div");
                boolean isSel = (selSk != null && selSk.id().equals(sk.id()))
                        || AuiDirectorHistory.isScaleKeySelected(sk.id());
                setAttr(marker, "class", isSel ? "kf-marker kf-marker-selected" : "kf-marker");
                setTextEl(marker, "×" + formatDecimal(sk.scale()));
                setInlineStyle(marker, "left", String.format(Locale.ROOT, "%.2f%%", markerPct));
                setInlineStyle(marker, "width", "32px");
                setInlineStyle(marker, "margin-left", "-16px");
                String skId = sk.id();
                int skTick = sk.atTick();
                Object capMarker = marker;
                Object capLane = scaleLane;
                int capAxisMax = axisMax;
                onEventWithArg(marker, "mousedown", ev -> {
                    AuiDomAdapter.preventDefault(ev);
                    AuiDomAdapter.clearTextSelections(doc);
                    clearFocusedInput(doc);
                    clipDragMode = ClipDragMode.SCALE_KEY_MOVE;
                    dragClipId = skId;
                    dragClipEl = capMarker;
                    dragLaneEl = capLane;
                    dragAxisMax = capAxisMax;
                    dragClipStartTick = skTick;
                    dragStartClientX = AuiDomAdapter.clientX(ev);
                    dragMoved = false;
                    dragPendingValue = -1.0D;
                    setStatusSafe(doc, "左右拖动移动倍率节点 " + skId + " 调整时刻（Ctrl+点击多选）");
                });
                append(scaleLane, marker);
            }
        }

        // Track 7 (Boundary — static or smooth keyframed curve!) & Track 8 (Backdrop/Sky/Anchor)
        hydrateStageLevelTracks(doc, state);
        Object boundaryLane = byId(doc, "track-boundary");
        if (boundaryLane != null && hasBoundaryKeys) {
            clearChildren(boundaryLane);
            Object bar = createClip(doc, "关卡尺寸平滑曲线 (" + seg.boundaryKeys().size() + " 节点 · 拖动调时 / Ctrl+点击多选)",
                    "clip clip-boundary", 0.0D, 100.0D);
            onEvent(bar, "click", () -> {
                if (clipDragMode == ClipDragMode.NONE) {
                    clearFocusedInput(doc);
                    switchTabSafe(doc, "stage");
                }
            });
            append(boundaryLane, bar);
            StageDirectorSpec.BoundaryKeyframe selBk = ClientDirectorPreview.selectedBoundaryKey();
            for (StageDirectorSpec.BoundaryKeyframe bk : seg.boundaryKeys()) {
                if (!VIEWPORT.isPointVisible(bk.atTick())) continue;
                double markerPct = Math.max(0.8D, Math.min(99.2D, VIEWPORT.tickToPercent(bk.atTick())));
                Object marker = createEl(doc, "div");
                boolean isSel = (selBk != null && selBk.id().equals(bk.id()))
                        || AuiDirectorHistory.isBoundaryKeySelected(bk.id());
                setAttr(marker, "class", isSel ? "kf-marker kf-marker-selected" : "kf-marker");
                setTextEl(marker, bk.width() + "×" + bk.depth());
                setInlineStyle(marker, "left", String.format(Locale.ROOT, "%.2f%%", markerPct));
                setInlineStyle(marker, "width", "40px");
                setInlineStyle(marker, "margin-left", "-20px");
                String bkId = bk.id();
                int bkTick = bk.atTick();
                Object capMarker = marker;
                Object capLane = boundaryLane;
                int capAxisMax = axisMax;
                onEventWithArg(marker, "mousedown", ev -> {
                    AuiDomAdapter.preventDefault(ev);
                    AuiDomAdapter.clearTextSelections(doc);
                    clearFocusedInput(doc);
                    clipDragMode = ClipDragMode.BOUNDARY_KEY_MOVE;
                    dragClipId = bkId;
                    dragClipEl = capMarker;
                    dragLaneEl = capLane;
                    dragAxisMax = capAxisMax;
                    dragClipStartTick = bkTick;
                    dragStartClientX = AuiDomAdapter.clientX(ev);
                    dragMoved = false;
                    dragPendingValue = -1.0D;
                    setStatusSafe(doc, "左右拖动边界关键帧 " + bkId + " 调整时刻（Ctrl+点击多选）");
                });
                append(boundaryLane, marker);
            }
        }

        updateTrackVisibility(doc, hasFlight, hasEffects, hasMusic, hasSpawns, hasScripts, hasScale, true, true);
        if (hasBoundaryKeys && !TRACK_VISIBILITY_OVERRIDES.containsKey("boundary")) {
            TRACK_AUTO_VISIBLE.put("boundary", true);
            applyTrackVisibilityDom(doc);
        }
    }

    private static void toggleTrackVisibility(Object doc, String trackKey) {
        boolean currentlyVisible = resolveTrackVisible(trackKey);
        TRACK_VISIBILITY_OVERRIDES.put(trackKey, !currentlyVisible);
        try {
            applyTrackVisibilityDom(doc);
        } catch (Exception ignored) {
        }
    }

    private static void updateTrackVisibility(Object doc, boolean hasFlight, boolean hasEffects, boolean hasMusic,
                                              boolean hasSpawns, boolean hasScripts, boolean hasScale,
                                              boolean hasBoundary, boolean hasBackdrop) throws Exception {
        TRACK_HAS_CONTENT.put("flight", hasFlight);
        TRACK_HAS_CONTENT.put("effects", hasEffects);
        TRACK_HAS_CONTENT.put("music", hasMusic);
        TRACK_HAS_CONTENT.put("spawns", hasSpawns);
        TRACK_HAS_CONTENT.put("scripts", hasScripts);
        TRACK_HAS_CONTENT.put("scale", hasScale);
        TRACK_HAS_CONTENT.put("boundary", hasBoundary);
        TRACK_HAS_CONTENT.put("backdrop", hasBackdrop);

        // Segment-level tracks auto-show when configured and auto-hide when unset;
        // Stage-level tracks (boundary/backdrop) stay hidden until toggled on so the dock stays compact.
        TRACK_AUTO_VISIBLE.put("flight", hasFlight);
        TRACK_AUTO_VISIBLE.put("effects", hasEffects);
        TRACK_AUTO_VISIBLE.put("music", hasMusic);
        TRACK_AUTO_VISIBLE.put("spawns", hasSpawns);
        TRACK_AUTO_VISIBLE.put("scripts", hasScripts);
        TRACK_AUTO_VISIBLE.put("scale", hasScale);
        TRACK_AUTO_VISIBLE.put("boundary", false);
        TRACK_AUTO_VISIBLE.put("backdrop", false);

        applyTrackVisibilityDom(doc);
    }

    private static boolean resolveTrackVisible(String trackKey) {
        Boolean override = TRACK_VISIBILITY_OVERRIDES.get(trackKey);
        if (override != null) {
            return override;
        }
        return Boolean.TRUE.equals(TRACK_AUTO_VISIBLE.get(trackKey));
    }

    private static void applyTrackVisibilityDom(Object doc) throws Exception {
        int visibleCount = 0;
        for (String key : ALL_TRACKS) {
            boolean visible = resolveTrackVisible(key);
            boolean hasContent = Boolean.TRUE.equals(TRACK_HAS_CONTENT.get(key));
            if (visible) {
                visibleCount++;
            }
            Object row = byId(doc, "row-" + key);
            if (row != null) {
                setAttr(row, "class", visible ? "track-row" : "track-row track-row-hidden");
            }
            Object pill = byId(doc, "trk-toggle-" + key);
            if (pill != null) {
                String cls = visible ? "track-pill track-pill-on"
                        : (hasContent ? "track-pill track-pill-has" : "track-pill");
                setAttr(pill, "class", cls);
            }
        }
        int visibleRows = Math.min(5, visibleCount);
        int tracksHeight = visibleRows * 34;
        int dockHeight = 34 + 24 + 20 + tracksHeight + 4;
        currentTimelineDockHeight = dockHeight;

        Object tracksWrap = byId(doc, "tracks-wrap");
        if (tracksWrap != null) {
            setInlineStyle(tracksWrap, "height", tracksHeight + "px");
        }
        Object timelineDock = byId(doc, "timeline-dock");
        if (timelineDock != null) {
            setInlineStyle(timelineDock, "height", dockHeight + "px");
        }
        Object inspectorDock = byId(doc, "inspector-dock");
        if (inspectorDock != null) {
            setInlineStyle(inspectorDock, "bottom", (dockHeight + 12) + "px");
        }
    }

    private static void updatePlayheadOnly(Object doc) throws Exception {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        int axisMax = seg == null ? 600 : timelineDuration(seg);
        int tick = ClientDirectorPreview.displayTick();
        if (tick == lastRenderedTick && !scrubbingTimelineLane) {
            return;
        }
        lastRenderedTick = tick;
        VIEWPORT.setTotalTicks(axisMax);
        // Auto-follow playhead smoothly during active playback when zoomed in
        StageDirectorStatePacket st = ClientDirectorPreview.current();
        if (st != null && st.running() && !st.paused() && !scrubbingTimelineLane
                && VIEWPORT.isZoomed() && VIEWPORT.ensureTickVisible(tick)) {
            hydrateTimelineRuler(doc);
            hydrateTracks(doc, st, seg, axisMax);
            updateZoomUi(doc);
        }
        setText(doc, "tick-readout", String.format(Locale.ROOT,
                "t=%d/%d (%.1fs/%.1fs)", tick, axisMax, tick / 20.0D, axisMax / 20.0D));
        Object line = byId(doc, "playhead-line");
        if (line != null) {
            double pct = VIEWPORT.tickToPercent(tick);
            if (pct < -0.5D || pct > 100.5D) {
                setInlineStyle(line, "display", "none");
            } else {
                setInlineStyle(line, "display", "block");
                setInlineStyle(line, "left", String.format(Locale.ROOT, "%.2f%%", Math.max(0.0D, Math.min(100.0D, pct))));
            }
        }
    }

    private static void switchTabSafe(Object doc, String tab) {
        try {
            switchTab(doc, tab);
        } catch (Exception ignored) {
        }
    }

    private static void switchTab(Object doc, String tab) throws Exception {
        activeTab = tab;
        for (String name : ALL_TABS) {
            Object btn = byId(doc, "tab-" + name);
            if (btn != null) {
                setAttr(btn, "class", name.equals(tab) ? "btn btn-tab-active" : "btn");
            }
            Object pane = byId(doc, "pane-" + name);
            if (pane != null) {
                setAttr(pane, "class", name.equals(tab) ? "pane" : "pane pane-hidden");
            }
        }
    }

    private static void stepScrub(int delta) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        int max = seg == null ? 600 : timelineDuration(seg);
        int next = Math.max(0, Math.min(max, ClientDirectorPreview.displayTick() + delta));
        String segId = seg == null ? "" : seg.id();
        sendTransport(StageDirectorActionPacket.TransportOp.PAUSE, segId, next);
        sendTransport(StageDirectorActionPacket.TransportOp.SEEK, segId, next);
    }

    @Nullable
    static StageDirectorSpec.Segment ensureSegmentForEdit(Object doc) {
        StageDirectorStatePacket state = ClientDirectorPreview.current();
        if (state == null || !state.enabled()) {
            setStatusSafe(doc, "等待服务端同步导演状态（请确认拥有 OP 权限）");
            return null;
        }
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg != null) {
            return seg;
        }
        StageDirectorSpec spec = ClientDirectorPreview.spec();
        int idx = spec.segments().size() + 1;
        String id = "seg_" + idx;
        while (spec.findSegment(id) != null) {
            idx++;
            id = "seg_" + idx;
        }
        return new StageDirectorSpec.Segment(
                id, "幕 " + idx, 600, StageDirectorSpec.AdvanceMode.TIMER, 0, "", "",
                List.of(), null, List.of(), List.of());
    }

    private static void addNewSegment(Object doc) {
        StageDirectorStatePacket state = ClientDirectorPreview.current();
        if (state == null || !state.enabled()) {
            setStatusSafe(doc, "等待服务端同步导演状态（请确认拥有 OP 权限）");
            return;
        }
        StageDirectorSpec spec = ClientDirectorPreview.spec();
        int idx = spec.segments().size() + 1;
        String id = "seg_" + idx;
        while (spec.findSegment(id) != null) {
            idx++;
            id = "seg_" + idx;
        }
        StageDirectorSpec.FlightClip defaultClip = new StageDirectorSpec.FlightClip("cam_1", 0,
                StageDirectorSpec.FlightRef.preset(
                        StageFlightPresets.PresetSpec.defaults(StageFlightPresets.Preset.FORWARD),
                        StageClientScene.Transition.FADE, 16));
        StageDirectorSpec.Segment added = new StageDirectorSpec.Segment(
                id, "幕 " + idx, 600, StageDirectorSpec.AdvanceMode.TIMER, 0, "", "",
                List.of(defaultClip), null, List.of(), List.of());
        StageDirectorSpec updated = spec.withSegment(added);
        saveDirectorSpec(doc, updated, "已新增幕: " + id);
        sendTransport(StageDirectorActionPacket.TransportOp.JUMP, id, 0);
    }

    private static void createScriptCueAtPlayhead(Object doc) {
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (seg == null) return;
        int tick = ClientDirectorPreview.displayTick();
        int idx = seg.events().size() + 1;
        String id;
        while (true) {
            String candidate = "cue_" + idx;
            if (seg.events().stream().noneMatch(e -> e.id().equals(candidate))) {
                id = candidate;
                break;
            }
            idx++;
        }
        StageDirectorSpec.EventSpec ev = new StageDirectorSpec.EventSpec(
                id, tick, 1, 0, "", new Vec3(0, 6, 0), 180.0F, 0.0F,
                StageDirectorSpec.EventSpec.Kind.CUE, "", "", StageDirectorSpec.EventSpec.Role.MOB,
                "story:cue", "{}", "");
        ClientDirectorPreview.selectEvent(id);
        AuiDirectorHistory.selectOnlyEvent(id);
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withEvent(ev)),
                "已新增脚本 Cue 节点 " + id + " @" + tick + "t");
    }

    private static void createPointAtCursorCenter(Object doc, @Nullable StageDirectorPreviewSpi.CuePreset preset) {
        Minecraft mc = Minecraft.getInstance();
        ClientStageSession.Snapshot session = ClientStageSession.active();
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (mc.player == null || session == null || seg == null) {
            return;
        }
        Vec3 worldRef = StudioCameraController.isActive() ? StudioCameraController.orbitPivot() : mc.player.position();
        net.minecraft.world.phys.AABB bounds = session.boundary().bounds(session.stageOrigin());
        Vec3 clamped = new Vec3(
                net.minecraft.util.Mth.clamp(worldRef.x, bounds.minX + 1.0D, bounds.maxX - 1.0D),
                net.minecraft.util.Mth.clamp(worldRef.y, bounds.minY + 1.0D, bounds.maxY - 1.0D),
                net.minecraft.util.Mth.clamp(worldRef.z, bounds.minZ + 1.0D, bounds.maxZ - 1.0D));
        Vec3 local = clamped.subtract(Vec3.atLowerCornerOf(session.stageOrigin()));
        local = new Vec3(round2(local.x), round2(local.y), round2(local.z));
        float yaw = StudioCameraController.isActive() ? StudioCameraController.yaw() : mc.player.getYRot();
        float pitch = StudioCameraController.isActive() ? StudioCameraController.pitch() : mc.player.getXRot();
        String prefix = preset != null ? preset.id() : "pt";
        int idx = seg.events().size() + 1;
        String id;
        while (true) {
            String candidate = prefix + "_" + idx;
            if (seg.events().stream().noneMatch(e -> e.id().equals(candidate))) {
                id = candidate;
                break;
            }
            idx++;
        }
        StageDirectorSpec.EventSpec ev;
        if (preset != null) {
            StageDirectorSpec.EventSpec.Role role = StageDirectorSpec.EventSpec.Role.MOB;
            try {
                role = StageDirectorSpec.EventSpec.Role.valueOf(preset.defaultRole().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
            ev = new StageDirectorSpec.EventSpec(
                    id, ClientDirectorPreview.displayTick(), 1, 0, "", local,
                    Math.round(yaw * 10.0F) / 10.0F, Math.round(pitch * 10.0F) / 10.0F,
                    StageDirectorSpec.EventSpec.Kind.CUE, "", "", role,
                    preset.cueId(), preset.defaultPayloadJson(), "");
        } else {
            ev = new StageDirectorSpec.EventSpec(
                    id, ClientDirectorPreview.displayTick(), 1, 0, "", local,
                    Math.round(yaw * 10.0F) / 10.0F, Math.round(pitch * 10.0F) / 10.0F,
                    StageDirectorSpec.EventSpec.Kind.CUE, "", "", StageDirectorSpec.EventSpec.Role.MOB,
                    "stage:custom_cue", "{}", "");
        }
        ClientDirectorPreview.selectEvent(id);
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withEvent(ev)), "已新建点位: " + id);
    }

    private static void deleteSelectedPoint(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        String selId = ClientDirectorPreview.selectedEventId();
        if (seg == null || selId == null) {
            setStatusSafe(doc, "当前未选中任何点位");
            return;
        }
        ClientDirectorPreview.selectEvent(null);
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withoutEvent(selId)), "已删除点位: " + selId);
    }

    private static void fillReferenceCoordsIntoPointForm(Object doc) {
        Minecraft mc = Minecraft.getInstance();
        ClientStageSession.Snapshot session = ClientStageSession.active();
        if (mc.player == null || session == null) return;
        Vec3 worldRef = StudioCameraController.isActive() ? StudioCameraController.orbitPivot() : mc.player.position();
        Vec3 local = worldRef.subtract(Vec3.atLowerCornerOf(session.stageOrigin()));
        float yaw = StudioCameraController.isActive() ? StudioCameraController.yaw() : mc.player.getYRot();
        float pitch = StudioCameraController.isActive() ? StudioCameraController.pitch() : mc.player.getXRot();
        try {
            setVal(doc, "pt-x", formatDecimal(round2(local.x)));
            setVal(doc, "pt-y", formatDecimal(round2(local.y)));
            setVal(doc, "pt-z", formatDecimal(round2(local.z)));
            setVal(doc, "pt-yaw", formatDecimal(Math.round(yaw * 10.0F) / 10.0F));
            setVal(doc, "pt-pitch", formatDecimal(Math.round(pitch * 10.0F) / 10.0F));
            setStatus(doc, "已填入当前视角中心坐标，点击「保存点位修改」生效");
        } catch (Exception ignored) {
        }
    }

    private static void savePointForm(Object doc) {
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            String oldId = ClientDirectorPreview.selectedEventId();
            String id = getVal(doc, "pt-id").trim();
            if (id.isEmpty()) id = oldId != null ? oldId : "pt_1";
            StageDirectorSpec.EventSpec.Kind kind = parseEnumOrDefault(
                    StageDirectorSpec.EventSpec.Kind.class, getVal(doc, "pt-kind"),
                    StageDirectorSpec.EventSpec.Kind.SPAWN_ENTITY);
            int tick = Math.max(0, parseIntSafe(getVal(doc, "pt-tick"), 0));
            int repeat = Math.max(1, parseIntSafe(getVal(doc, "pt-repeat"), 1));
            int interval = Math.max(0, parseIntSafe(getVal(doc, "pt-interval"), 0));
            if (repeat > 1 && interval == 0) interval = 20;
            Vec3 pos = new Vec3(
                    parseDoubleSafe(getVal(doc, "pt-x"), 0),
                    parseDoubleSafe(getVal(doc, "pt-y"), 8),
                    parseDoubleSafe(getVal(doc, "pt-z"), 12));
            float yaw = (float) parseDoubleSafe(getVal(doc, "pt-yaw"), 180);
            float pitch = (float) parseDoubleSafe(getVal(doc, "pt-pitch"), 0);
            StageDirectorSpec.EventSpec.Role role = parseEnumOrDefault(
                    StageDirectorSpec.EventSpec.Role.class, getVal(doc, "pt-role"),
                    StageDirectorSpec.EventSpec.Role.MOB);
            String entityType = getVal(doc, "pt-entity").trim();
            String cueId = getVal(doc, "pt-cue").trim();
            String payload = getVal(doc, "pt-payload").trim();
            String cmd = getVal(doc, "pt-cmd").trim();
            if (kind == StageDirectorSpec.EventSpec.Kind.SPAWN_ENTITY && entityType.isEmpty()) {
                entityType = "minecraft:allay";
            }
            if (kind == StageDirectorSpec.EventSpec.Kind.CUE && cueId.isEmpty()) {
                cueId = "yh:wave_spell";
            }
            if (kind == StageDirectorSpec.EventSpec.Kind.COMMAND && cmd.isEmpty()) {
                cmd = "say Director event";
            }
            StageDirectorSpec.EventSpec updated = new StageDirectorSpec.EventSpec(
                    id, tick, repeat, interval, "", pos, yaw, pitch, kind,
                    entityType, "", role, cueId, payload.isEmpty() ? "{}" : payload, cmd);
            StageDirectorSpec.Segment base = (oldId != null && !oldId.equals(id)) ? seg.withoutEvent(oldId) : seg;
            ClientDirectorPreview.selectEvent(id);
            saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(base.withEvent(updated)), "已保存点位: " + id);
        } catch (Exception e) {
            setStatusSafe(doc, "点位保存失败: " + e.getMessage());
        }
    }

    private static void saveMusicForm(Object doc, boolean clear) {
        StageDirectorSpec.Segment seg = clear ? ClientDirectorPreview.currentSegment() : ensureSegmentForEdit(doc);
        if (seg == null) {
            if (clear) setStatusSafe(doc, "当前模板尚无幕可清除音乐");
            return;
        }
        try {
            StageDirectorSpec.MusicSpec music = clear ? null : new StageDirectorSpec.MusicSpec(
                    getVal(doc, "mu-cue"),
                    getVal(doc, "mu-ambient"),
                    getVal(doc, "mu-combat"),
                    parseIntSafe(getVal(doc, "mu-rank"), 60),
                    parseIntSafe(getVal(doc, "mu-ttl"), 15000),
                    parseIntSafe(getVal(doc, "mu-fade"), 800),
                    !"false".equalsIgnoreCase(getVal(doc, "mu-switch")));
            saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withMusic(music)),
                    clear ? "已清除本幕音乐" : "已保存本幕 MBM 音乐轨");
        } catch (Exception e) {
            setStatusSafe(doc, "音乐保存失败: " + e.getMessage());
        }
    }

    private static void saveSegmentForm(Object doc) {
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            String name = getVal(doc, "seg-name").trim();
            int dur = Math.max(20, parseIntSafe(getVal(doc, "seg-dur"), 600));
            StageDirectorSpec.AdvanceMode adv = parseEnumOrDefault(
                    StageDirectorSpec.AdvanceMode.class, getVal(doc, "seg-adv"),
                    StageDirectorSpec.AdvanceMode.TIMER);
            int timeout = Math.max(0, parseIntSafe(getVal(doc, "seg-timeout"), 0));
            String next = getVal(doc, "seg-next").trim();
            String rawScale = getVal(doc, "seg-move-scale").trim();
            Float moveScale = rawScale.isEmpty() ? null : clampMovementScale(parseDoubleSafe(rawScale, 1.0D));
            StageDirectorSpec.Segment updated = seg.withMeta(name, dur, adv, timeout, next, moveScale);
            saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(updated), "已保存幕属性: " + seg.id());
        } catch (Exception e) {
            setStatusSafe(doc, "幕属性保存失败: " + e.getMessage());
        }
    }

    private static void deleteCurrentSegment(Object doc) {
        StageDirectorSpec spec = ClientDirectorPreview.spec();
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null || spec.segments().size() <= 1) {
            setStatusSafe(doc, "至少需保留 1 幕");
            return;
        }
        List<StageDirectorSpec.Segment> kept = new ArrayList<>();
        for (StageDirectorSpec.Segment s : spec.segments()) {
            if (!s.id().equals(seg.id())) kept.add(s);
        }
        saveDirectorSpec(doc, new StageDirectorSpec(spec.format(), spec.autoStart(), kept), "已删除幕: " + seg.id());
    }

    private static void applyBoundaryPreset(Object doc, int w, int d, int h, String label) {
        setValSafe(doc, "bd-w", String.valueOf(w));
        setValSafe(doc, "bd-d", String.valueOf(d));
        setValSafe(doc, "bd-h", String.valueOf(h));
        saveBoundaryForm(doc, "已应用「" + label + "」关卡尺寸: " + w + "×" + d + "×" + h);
    }

    private static void saveBoundaryForm(Object doc) {
        saveBoundaryForm(doc, null);
    }

    private static void saveBoundaryForm(Object doc, @Nullable String customMsg) {
        try {
            int w = Math.max(vibe.liteming.dynamicstage.stage.StageBoundary.MIN_HORIZONTAL_SIZE,
                    Math.min(vibe.liteming.dynamicstage.stage.StageBoundary.MAX_HORIZONTAL_SIZE,
                            parseIntSafe(getVal(doc, "bd-w"), 60)));
            int d = Math.max(vibe.liteming.dynamicstage.stage.StageBoundary.MIN_HORIZONTAL_SIZE,
                    Math.min(vibe.liteming.dynamicstage.stage.StageBoundary.MAX_HORIZONTAL_SIZE,
                            parseIntSafe(getVal(doc, "bd-d"), 60)));
            int h = Math.max(vibe.liteming.dynamicstage.stage.StageBoundary.MIN_HEIGHT,
                    Math.min(vibe.liteming.dynamicstage.stage.StageBoundary.MAX_HEIGHT,
                            parseIntSafe(getVal(doc, "bd-h"), 18)));
            int color = parseBoundaryColor(getVal(doc, "bd-color"));
            boolean barrier = !"false".equalsIgnoreCase(getVal(doc, "bd-barrier"));
            boolean confine = !"false".equalsIgnoreCase(getVal(doc, "bd-confine"));
            DynamicStageNetwork.sendDirectorAction(
                    StageDirectorActionPacket.updateBoundary(w, d, h, color, barrier, confine));
            setStatus(doc, customMsg != null ? customMsg
                    : "已实时更新关卡尺寸与边界: " + w + "×" + d + "×" + h);
        } catch (Exception e) {
            setStatusSafe(doc, "关卡尺寸更新失败: " + e.getMessage());
        }
    }

    static int parseBoundaryColor(String raw) {
        if (raw == null) {
            return vibe.liteming.dynamicstage.stage.StageBoundary.UNSET_COLOR;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "client".equalsIgnoreCase(trimmed) || "default".equalsIgnoreCase(trimmed)) {
            return vibe.liteming.dynamicstage.stage.StageBoundary.UNSET_COLOR;
        }
        if (trimmed.startsWith("#")) {
            trimmed = trimmed.substring(1);
        }
        if (!trimmed.matches("[0-9A-Fa-f]{6}")) {
            throw new IllegalArgumentException("边界颜色需为 6 位十六进制 (如 FF4858) 或 client");
        }
        return Integer.parseInt(trimmed, 16) & 0xFFFFFF;
    }

    private static void saveSceneForm(Object doc) {
        try {
            BlockPos anchor = new BlockPos(
                    parseIntSafe(getVal(doc, "sc-ax"), 0),
                    parseIntSafe(getVal(doc, "sc-ay"), 80),
                    parseIntSafe(getVal(doc, "sc-az"), 0));
            float blur = (float) Math.max(0.0D, Math.min(StageClientScene.MAX_BLUR_RADIUS,
                    parseDoubleSafe(getVal(doc, "sc-blur"), 0.0D)));
            StageClientScene.SkyMode sky = parseEnumOrDefault(
                    StageClientScene.SkyMode.class, getVal(doc, "sc-sky"), StageClientScene.SkyMode.OVERWORLD);
            long dayTime = Math.max(0L, parseLongSafe(getVal(doc, "sc-time"), 6000L));
            float moveScale = clampMovementScale(parseDoubleSafe(getVal(doc, "sc-move-scale"), 1.0D));
            DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.updateScene(
                    anchor, blur, sky, dayTime, moveScale));
            setStatus(doc, "已实时应用舞台 LOD 背景与默认移动倍率 ×" + formatDecimal(moveScale));
        } catch (Exception e) {
            setStatusSafe(doc, "舞台背景更新失败: " + e.getMessage());
        }
    }

    static void saveDirectorSpec(Object doc, StageDirectorSpec spec, String okMsg) {
        AuiDirectorHistory.recordUndo(ClientDirectorPreview.spec());
        sendDirectorSpecWithoutHistory(doc, spec, okMsg);
    }

    private static void sendDirectorSpecWithoutHistory(Object doc, StageDirectorSpec spec, String okMsg) {
        DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.saveDirector(spec.toJson().toString()));
        setStatusSafe(doc, okMsg);
    }

    static void sendTransport(StageDirectorActionPacket.TransportOp op, String segId, int tick) {
        DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.transport(op, segId, tick));
    }

    private static void applyTimelineSegmentSeconds(Object doc) {
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            double sec = parseDoubleSafe(getVal(doc, "tb-seg-sec"), seg.durationTicks() / 20.0D);
            int ticks = Math.max(20, Math.min(StageDirectorSpec.MAX_DURATION_TICKS, (int) Math.round(sec * 20.0D)));
            StageDirectorSpec.Segment updated = seg.withMeta(
                    seg.name(), ticks, seg.advance(), seg.advanceTimeoutTicks(),
                    seg.nextSegmentId(), seg.lodMovementScale());
            saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(updated),
                    "已设置本幕时长: " + formatDecimal(ticks / 20.0D) + "s (" + ticks + " ticks)");
        } catch (Exception e) {
            setStatusSafe(doc, "设置幕时长失败: " + e.getMessage());
        }
    }

    private static void applyTimelineMovementScale(Object doc) {
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            String raw = getVal(doc, "tb-move-scale").trim();
            Float scale = raw.isEmpty() ? null : clampMovementScale(parseDoubleSafe(raw, 1.0D));
            StageDirectorSpec.Segment updated = seg.withLodMovementScale(scale);
            String msg = scale == null
                    ? "已清除本幕倍率覆写，恢复沿用舞台默认倍率"
                    : "已设置本幕 LOD 移动倍率: ×" + formatDecimal(scale);
            saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(updated), msg);
        } catch (Exception e) {
            setStatusSafe(doc, "设置移动倍率失败: " + e.getMessage());
        }
    }

    private static float clampMovementScale(double raw) {
        double clamped = Math.max(StageClientScene.MIN_LOD_MOVEMENT_SCALE,
                Math.min(StageClientScene.MAX_LOD_MOVEMENT_SCALE, raw));
        return Math.round((float) clamped * 100.0F) / 100.0F;
    }

    private static void handleStudioKeyDown(Object doc, Object keyEvent) {
        if (keyEvent == null || keyEventKeyCodeField == null || isTextEntryFocused(doc)) {
            return;
        }
        try {
            int keyCode = keyEventKeyCodeField.getInt(keyEvent);
            boolean ctrl = (keyEventControlField != null && keyEventControlField.getBoolean(keyEvent))
                    || (keyEventMetaField != null && keyEventMetaField.getBoolean(keyEvent));
            boolean shift = keyEventShiftField != null && keyEventShiftField.getBoolean(keyEvent);
            boolean repeat = keyEventRepeatField != null && keyEventRepeatField.getBoolean(keyEvent);
            boolean handled = false;

            if (ctrl && keyCode == GLFW.GLFW_KEY_Z) {
                if (shift) {
                    handled = performRedo(doc);
                } else {
                    handled = performUndo(doc);
                }
            } else if (ctrl && keyCode == GLFW.GLFW_KEY_Y) {
                handled = performRedo(doc);
            } else if (ctrl && !repeat && keyCode == GLFW.GLFW_KEY_A) {
                handled = performSelectAll(doc);
            } else if (ctrl && !repeat && keyCode == GLFW.GLFW_KEY_C) {
                handled = performCopy(doc);
            } else if (ctrl && !repeat && keyCode == GLFW.GLFW_KEY_X) {
                handled = performCut(doc);
            } else if (ctrl && !repeat && keyCode == GLFW.GLFW_KEY_V) {
                handled = performPaste(doc);
            } else if (!ctrl && !repeat && keyCode == GLFW.GLFW_KEY_SPACE) {
                handled = togglePlayPause(doc);
            } else if (!ctrl && keyCode == GLFW.GLFW_KEY_LEFT) {
                if (Screen.hasAltDown()) {
                    handled = performNudgeSelected(doc, shift ? -20 : -5);
                } else {
                    stepScrub(shift ? -20 : -5);
                    handled = true;
                }
            } else if (!ctrl && keyCode == GLFW.GLFW_KEY_RIGHT) {
                if (Screen.hasAltDown()) {
                    handled = performNudgeSelected(doc, shift ? 20 : 5);
                } else {
                    stepScrub(shift ? 20 : 5);
                    handled = true;
                }
            } else if (!ctrl && !repeat && (keyCode == GLFW.GLFW_KEY_DELETE || keyCode == GLFW.GLFW_KEY_BACKSPACE)) {
                handled = performDelete(doc);
            }

            if (handled && eventPreventDefault != null) {
                eventPreventDefault.invoke(keyEvent);
            }
        } catch (Throwable t) {
            LOGGER.warn("AUI Director Studio shortcut failed: {}", t.getMessage());
        }
    }

    private static boolean togglePlayPause(Object doc) {
        clearFocusedInput(doc);
        playFromCurrentCursor(doc, true);
        return true;
    }

    /**
     * Plays or pauses from the currently selected segment and playhead tick.
     * - If currently playing and {@code allowPause} is true → PAUSE.
     * - If already paused at the exact same segment & tick without scrubbing → RESUME (keeps live mobs intact).
     * - Otherwise (stopped/finished, scrubbed to a new tick, or switched segment) → SEEK(seg, tick) + RESUME.
     */
    private static void playFromCurrentCursor(Object doc, boolean allowPause) {
        StageDirectorStatePacket st = ClientDirectorPreview.current();
        if (allowPause && st != null && st.running() && !st.paused()) {
            sendTransport(StageDirectorActionPacket.TransportOp.PAUSE, "", 0);
            setStatusSafe(doc, "已暂停播放 (Space)");
            return;
        }
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null) {
            sendTransport(StageDirectorActionPacket.TransportOp.START, "", 0);
            setStatusSafe(doc, "开始播放");
            return;
        }
        int tick = ClientDirectorPreview.displayTick();
        boolean scrubbed = ClientDirectorPreview.isScrubbingLocally() || scrubbingSlider;
        boolean samePausedCursor = st != null && st.running() && st.paused()
                && !scrubbed && seg.id().equals(st.segmentId()) && tick == st.segmentTick()
                && tick < seg.durationTicks();
        scrubbingSlider = false;
        ClientDirectorPreview.setLocalScrubTick(null);
        if (samePausedCursor) {
            sendTransport(StageDirectorActionPacket.TransportOp.RESUME, "", 0);
            setStatusSafe(doc, "继续播放 @" + tick + "t");
        } else {
            int playTick = tick >= seg.durationTicks() ? 0 : Math.max(0, tick);
            sendTransport(StageDirectorActionPacket.TransportOp.SEEK, seg.id(), playTick);
            sendTransport(StageDirectorActionPacket.TransportOp.RESUME, seg.id(), playTick);
            setStatusSafe(doc, "从 " + seg.name() + " @" + playTick + "t 播放");
        }
    }

    private static void hydrateNextSegmentDropdown(Object doc, StageDirectorSpec spec,
                                                   StageDirectorSpec.Segment currentSeg) throws Exception {
        Object select = byId(doc, "seg-next");
        if (select == null) {
            return;
        }
        clearChildren(select);
        Object optSeq = createEl(doc, "option");
        setAttr(optSeq, "value", "");
        setTextEl(optSeq, "(顺序下一幕)");
        append(select, optSeq);

        for (StageDirectorSpec.Segment s : spec.segments()) {
            Object opt = createEl(doc, "option");
            setAttr(opt, "value", s.id());
            String label = s.id().equals(currentSeg.id())
                    ? s.name() + " (" + s.id() + " · 循环本幕)"
                    : s.name() + " (" + s.id() + ")";
            setTextEl(opt, label);
            append(select, opt);
        }

        Object optEnd = createEl(doc, "option");
        setAttr(optEnd, "value", "end");
        setTextEl(optEnd, "结束通关 (end)");
        append(select, optEnd);

        String target = currentSeg.nextSegmentId();
        boolean valid = target.isEmpty() || "end".equalsIgnoreCase(target) || spec.findSegment(target) != null;
        setVal(doc, "seg-next", valid ? target : "");
    }

    private static boolean performUndo(Object doc) {
        StageDirectorSpec restored = AuiDirectorHistory.undo(ClientDirectorPreview.spec());
        if (restored == null) {
            setStatusSafe(doc, "没有可撤销的操作");
            return true;
        }
        sendDirectorSpecWithoutHistory(doc, restored, "已撤销上一步修改 (Ctrl+Z)");
        return true;
    }

    private static boolean performRedo(Object doc) {
        StageDirectorSpec restored = AuiDirectorHistory.redo(ClientDirectorPreview.spec());
        if (restored == null) {
            setStatusSafe(doc, "没有可重做的操作");
            return true;
        }
        sendDirectorSpecWithoutHistory(doc, restored, "已重做修改 (Ctrl+Y)");
        return true;
    }

    private static void seedPrimaryIntoMultiSelection() {
        if (AuiDirectorHistory.timelineSelectionCount() > 0) {
            return;
        }
        if ("effect".equals(activeTab) && ClientDirectorPreview.selectedEffect() != null) {
            AuiDirectorHistory.selectOnlyEffect(ClientDirectorPreview.selectedEffect().id());
        } else if ("flight".equals(activeTab) && ClientDirectorPreview.selectedFlightClip() != null) {
            AuiDirectorHistory.selectOnlyFlightClip(ClientDirectorPreview.selectedFlightClip().id());
        } else if ("stage".equals(activeTab) && ClientDirectorPreview.selectedScaleKey() != null) {
            AuiDirectorHistory.selectOnlyScaleKey(ClientDirectorPreview.selectedScaleKey().id());
        } else if ("stage".equals(activeTab) && ClientDirectorPreview.selectedBoundaryKey() != null) {
            AuiDirectorHistory.selectOnlyBoundaryKey(ClientDirectorPreview.selectedBoundaryKey().id());
        } else if (ClientDirectorPreview.selectedEvent() != null) {
            AuiDirectorHistory.selectOnlyEvent(ClientDirectorPreview.selectedEvent().id());
        }
    }

    private static boolean performSelectAll(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null) return false;
        AuiDirectorHistory.selectAllTimeline(seg);
        ClientDirectorPreview.bumpRevision();
        setStatusSafe(doc, "已全选本幕 " + AuiDirectorHistory.describeTimelineSelection()
                + " (Ctrl+C 复制 · Alt+←/→ 整体平移 · Del 删除)");
        return true;
    }

    private static boolean performNudgeSelected(Object doc, int deltaTicks) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null) return false;
        seedPrimaryIntoMultiSelection();
        StageDirectorSpec.Segment nudged = AuiDirectorHistory.nudgeSelectedTimeline(seg, deltaTicks);
        if (nudged == null) {
            return false;
        }
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(nudged),
                "已整体平移 " + AuiDirectorHistory.describeTimelineSelection()
                        + (deltaTicks > 0 ? " +" : " ") + deltaTicks + "t");
        return true;
    }

    private static boolean performCopy(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        // 1. If user explicitly multi-selected keyframes or is editing keyframes without cross-track multi-selection
        if (!AuiDirectorHistory.selectedKeyframeIndices().isEmpty() && AuiFlightPanelController.copySelectedKeyframe(doc)) {
            return true;
        }
        // 2. Cross-track timeline multi-selection (or single selected clip/effect/event)
        if (seg != null) {
            if (AuiDirectorHistory.timelineSelectionCount() == 0) {
                if ("flight".equals(activeTab) && AuiFlightPanelController.hasEditableKeyframes()
                        && AuiFlightPanelController.copySelectedKeyframe(doc)) {
                    return true;
                }
                seedPrimaryIntoMultiSelection();
            }
            AuiDirectorHistory.TimelineBundle bundle = AuiDirectorHistory.copySelectedTimelineBundle(seg);
            if (bundle != null && !bundle.isEmpty()) {
                setStatusSafe(doc, "已复制 " + bundle.describe() + " · 移动播放头按 Ctrl+V 或点「📋 粘贴部署」");
                return true;
            }
        }
        if (AuiFlightPanelController.copySelectedKeyframe(doc)) {
            return true;
        }
        setStatusSafe(doc, "请先点击或 Ctrl+点击多选时间轴节点/关键帧后再复制");
        return true;
    }

    private static boolean performCut(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (!AuiDirectorHistory.selectedKeyframeIndices().isEmpty() && AuiFlightPanelController.cutSelectedKeyframe(doc)) {
            return true;
        }
        if (seg != null) {
            if (AuiDirectorHistory.timelineSelectionCount() == 0) {
                if ("flight".equals(activeTab) && AuiFlightPanelController.hasEditableKeyframes()
                        && AuiFlightPanelController.cutSelectedKeyframe(doc)) {
                    return true;
                }
                seedPrimaryIntoMultiSelection();
            }
            AuiDirectorHistory.TimelineBundle bundle = AuiDirectorHistory.copySelectedTimelineBundle(seg);
            if (bundle != null && !bundle.isEmpty()) {
                AuiDirectorHistory.DeleteResult del = AuiDirectorHistory.deleteSelectedTimeline(seg);
                ClientDirectorPreview.selectEvent(null);
                ClientDirectorPreview.selectEffect(null);
                saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(del.segment()),
                        "已剪切 " + bundle.describe() + " (Ctrl+V 粘贴部署 / Ctrl+Z 撤销)");
                return true;
            }
        }
        if (AuiFlightPanelController.cutSelectedKeyframe(doc)) {
            return true;
        }
        setStatusSafe(doc, "请先选中时间轴节点或关键帧后再剪切");
        return true;
    }

    private static boolean performPaste(Object doc) {
        AuiDirectorHistory.ClipboardKind kind = AuiDirectorHistory.clipboardKind();
        if (kind == AuiDirectorHistory.ClipboardKind.KEYFRAMES) {
            if (AuiFlightPanelController.pasteKeyframe(doc)) {
                return true;
            }
            setStatusSafe(doc, "当前镜头段未启用关键帧路径，无法粘贴关键帧");
            return true;
        }
        if (kind == AuiDirectorHistory.ClipboardKind.TIMELINE_BUNDLE) {
            StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
            if (seg == null) {
                return true;
            }
            int atTick = ClientDirectorPreview.displayTick();
            AuiDirectorHistory.PasteResult pasted = AuiDirectorHistory.pasteTimelineBundle(seg, atTick);
            if (pasted != null && pasted.totalCount() > 0) {
                AuiDirectorHistory.setTimelineSelection(
                        pasted.pastedFlightIds(), pasted.pastedEffectIds(), pasted.pastedEventIds(),
                        pasted.pastedScaleKeyIds(), pasted.pastedBoundaryKeyIds());
                if (!pasted.pastedEventIds().isEmpty()) {
                    ClientDirectorPreview.selectEvent(pasted.pastedEventIds().get(0));
                }
                if (!pasted.pastedFlightIds().isEmpty()) {
                    ClientDirectorPreview.selectFlightClip(pasted.pastedFlightIds().get(0));
                }
                if (!pasted.pastedEffectIds().isEmpty()) {
                    ClientDirectorPreview.selectEffect(pasted.pastedEffectIds().get(0));
                }
                if (!pasted.pastedScaleKeyIds().isEmpty()) {
                    ClientDirectorPreview.selectScaleKey(pasted.pastedScaleKeyIds().get(0));
                }
                if (!pasted.pastedBoundaryKeyIds().isEmpty()) {
                    ClientDirectorPreview.selectBoundaryKey(pasted.pastedBoundaryKeyIds().get(0));
                }
                saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(pasted.segment()),
                        "已在播放头 @" + atTick + "t 快速部署 " + AuiDirectorHistory.describeTimelineSelection()
                                + " (Alt+←/→ 可整体微调)");
                return true;
            }
        }
        setStatusSafe(doc, "剪贴板为空（选中或 Ctrl+多选节点后按 Ctrl+C / Ctrl+X）");
        return true;
    }

    private static boolean performDelete(Object doc) {
        if (!AuiDirectorHistory.selectedKeyframeIndices().isEmpty() && AuiFlightPanelController.hasEditableKeyframes()) {
            AuiFlightPanelController.deleteSelectedKeyframe(doc);
            return true;
        }
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg != null && AuiDirectorHistory.timelineSelectionCount() > 0) {
            AuiDirectorHistory.DeleteResult del = AuiDirectorHistory.deleteSelectedTimeline(seg);
            if (del.removedCount() > 0) {
                ClientDirectorPreview.selectEvent(null);
                ClientDirectorPreview.selectEffect(null);
                ClientDirectorPreview.selectScaleKey(null);
                ClientDirectorPreview.selectBoundaryKey(null);
                saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(del.segment()),
                        "已删除 " + del.removedCount() + " 个选中节点 (Ctrl+Z 可撤销)");
                return true;
            }
        }
        if ("effect".equals(activeTab) && ClientDirectorPreview.selectedEffect() != null) {
            AuiFlightPanelController.deleteSelectedEffect(doc);
            return true;
        }
        if ("flight".equals(activeTab) && AuiFlightPanelController.hasEditableKeyframes()) {
            AuiFlightPanelController.deleteSelectedKeyframe(doc);
            return true;
        }
        String selId = ClientDirectorPreview.selectedEventId();
        if (seg != null && selId != null) {
            deleteSelectedPoint(doc);
            return true;
        }
        if (AuiFlightPanelController.hasEditableKeyframes()) {
            AuiFlightPanelController.deleteSelectedKeyframe(doc);
            return true;
        }
        return false;
    }

    private static boolean isTextEntryFocused(Object doc) {
        if (docGetFocusedElement == null || elTagNameField == null) {
            return false;
        }
        try {
            Object focused = docGetFocusedElement.invoke(doc);
            if (focused == null) {
                return false;
            }
            Object rawTag = elTagNameField.get(focused);
            if (!(rawTag instanceof String tag)) {
                return false;
            }
            String lower = tag.toLowerCase(Locale.ROOT);
            if ("textarea".equals(lower)) {
                return true;
            }
            if ("input".equals(lower)) {
                String type = "";
                if (elGetAttribute != null) {
                    Object attr = elGetAttribute.invoke(focused, "type");
                    if (attr != null) {
                        type = attr.toString().trim().toLowerCase(Locale.ROOT);
                    }
                }
                return !("range".equals(type) || "button".equals(type)
                        || "checkbox".equals(type) || "radio".equals(type));
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void clearFocusedInput(Object doc) {
        if (docSetFocusedElement != null) {
            try {
                docSetFocusedElement.invoke(doc, new Object[]{null});
            } catch (Throwable ignored) {
            }
        }
    }

    private static void beginTimelineLaneScrub(Object doc, Object laneEl, Object mouseEvent, boolean onlyEmptySpace) {
        if (mouseEvent == null || mouseEventClientXField == null || elGetBoundingClientRect == null
                || domRectLeftField == null || domRectWidthField == null) {
            return;
        }
        if (clipDragMode != ClipDragMode.NONE || draggingKeyframeNode) {
            return;
        }
        if (onlyEmptySpace && eventTargetField != null) {
            try {
                Object target = eventTargetField.get(mouseEvent);
                if (target != laneEl) {
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        clearFocusedInput(doc);
        AuiDomAdapter.preventDefault(mouseEvent);
        AuiDomAdapter.clearTextSelections(doc);
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        scrubAxisMax = seg == null ? 600 : timelineDuration(seg);
        scrubbingTimelineLane = true;
        scrubLaneEl = laneEl;
        scrubPendingTick = -1;
        if (onlyEmptySpace && !Screen.hasControlDown() && !Screen.hasShiftDown()
                && AuiDirectorHistory.timelineSelectionCount() > 1) {
            AuiDirectorHistory.clearTimelineSelection();
            ClientDirectorPreview.bumpRevision();
        }
        handleTimelineLaneScrubMove(doc, mouseEvent);
    }

    private static void handleTimelineLaneScrubMove(Object doc, Object mouseEvent) {
        if (!scrubbingTimelineLane || scrubLaneEl == null) {
            return;
        }
        try {
            double clientX = AuiDomAdapter.clientX(mouseEvent);
            AuiDomAdapter.Rect rect = AuiDomAdapter.boundingRect(scrubLaneEl);
            if (!Double.isFinite(clientX) || rect == null || rect.width() < 16.0D) return;
            int tick = Math.max(0, Math.min(scrubAxisMax, VIEWPORT.fractionToTick(rect.fractionX(clientX))));
            scrubPendingTick = tick;
            ClientDirectorPreview.setLocalScrubTick(tick);
            updatePlayheadOnly(doc);
            String liveHint = "";
            StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
            if (seg != null && !seg.scaleKeys().isEmpty()) {
                float s = StageDirectorSpec.ScaleKeyframe.sampleAt(seg.scaleKeys(), tick, 1.0F);
                liveHint = " · 倍率×" + formatDecimal(s);
            }
            setStatusSafe(doc, String.format(Locale.ROOT,
                    "预览时间轴: t=%dt / %dt (%.2fs)%s · 松开同步",
                    tick, scrubAxisMax, tick / 20.0D, liveHint));
        } catch (Throwable ignored) {
        }
    }

    private static void handleTimelineLaneScrubCommit(Object doc) {
        if (!scrubbingTimelineLane) {
            return;
        }
        int tick = scrubPendingTick;
        scrubbingTimelineLane = false;
        scrubLaneEl = null;
        scrubPendingTick = -1;
        if (tick >= 0) {
            ClientDirectorPreview.setLocalScrubTick(tick);
            StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
            String segId = seg == null ? "" : seg.id();
            sendTransport(StageDirectorActionPacket.TransportOp.PAUSE, segId, tick);
            sendTransport(StageDirectorActionPacket.TransportOp.SEEK, segId, tick);
        }
    }

    private static void handleKeyframeDragMove(Object doc, Object mouseEvent) {
        if (!draggingKeyframeNode || dragKfLaneEl == null || dragKfMarkerEl == null) {
            return;
        }
        try {
            double clientX = AuiDomAdapter.clientX(mouseEvent);
            AuiDomAdapter.Rect rect = AuiDomAdapter.boundingRect(dragKfLaneEl);
            if (!Double.isFinite(clientX) || rect == null || rect.width() < 16.0D) return;
            double cursorTick = VIEWPORT.viewStartTick() + rect.fractionX(clientX) * VIEWPORT.viewSpanTicks();
            double clipDurTicks = Math.max(1.0D, dragKfDurationSec * 20.0D);
            double rawT = (cursorTick - dragKfClipStartTick) / clipDurTicks;
            double clampedT = Math.max(dragKfMinT, Math.min(dragKfMaxT, rawT));
            double snappedT = Math.round(clampedT * 200.0D) / 200.0D;
            snappedT = Math.max(dragKfMinT, Math.min(dragKfMaxT, snappedT));
            dragKfPendingT = snappedT;
            double absTick = dragKfClipStartTick + snappedT * clipDurTicks;
            double markerLeftPct = Math.max(0.5D, Math.min(99.5D, VIEWPORT.tickToPercent(absTick)));
            setInlineStyle(dragKfMarkerEl, "left", String.format(Locale.ROOT, "%.2f%%", markerLeftPct));
            int previewTick = (int) Math.round(absTick);
            setStatusSafe(doc, String.format(Locale.ROOT,
                    "拖拽关键帧 #%d 时间占比: %.1f%% (t=%dt · %.1fs) · 松开应用",
                    dragKfIndex + 1, snappedT * 100.0D, previewTick, previewTick / 20.0D));
        } catch (Throwable ignored) {
        }
    }

    private static void handleKeyframeDragCommit(Object doc) {
        if (!draggingKeyframeNode) {
            return;
        }
        String clipId = dragKfClipId;
        int idx = dragKfIndex;
        double startT = dragKfStartT;
        double targetT = dragKfPendingT;
        draggingKeyframeNode = false;
        dragKfClipId = null;
        dragKfIndex = -1;
        dragKfMarkerEl = null;
        dragKfLaneEl = null;
        dragKfPendingT = -1.0D;
        if (idx < 0 || clipId == null) {
            return;
        }
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null) {
            return;
        }
        if (targetT >= 0.0D && Math.abs(targetT - startT) > 0.002D) {
            switchTabSafe(doc, "flight");
            AuiFlightPanelController.applyKeyframeTime(doc, seg, clipId, idx, targetT);
        } else {
            switchTabSafe(doc, "flight");
            AuiFlightPanelController.selectKeyframeFromTimeline(doc, clipId, idx);
        }
    }

    /**
     * Classifies a pointer click on a timeline clip into {@code -1} (left trim edge),
     * {@code +1} (right trim edge), or {@code 0} (middle body drag/select) purely from bounding-rect geometry.
     * Clips narrower than 28px require zooming in before edge-trimming so clicks never mis-trigger accidental shrinks.
     */
    static int classifyClipZone(double clientX, double clipLeft, double clipWidth,
                                boolean allowLeft, boolean allowRight) {
        if (!Double.isFinite(clientX) || !Double.isFinite(clipWidth) || clipWidth < 28.0D) {
            return 0;
        }
        // Strict clip bounds check: never misclassify out-of-bounds clicks as edge trims.
        if (clientX < clipLeft - 1.0D || clientX > clipLeft + clipWidth + 1.0D) {
            return 0;
        }
        double edgeZone = Math.min(7.0D, clipWidth * 0.16D);
        if (allowLeft && clientX <= clipLeft + edgeZone) {
            return -1;
        }
        if (allowRight && clientX >= clipLeft + clipWidth - edgeZone) {
            return 1;
        }
        return 0;
    }

    private static int detectClipZone(Object clipEl, Object mouseEvent, boolean allowLeft, boolean allowRight) {
        double cx = AuiDomAdapter.clientX(mouseEvent);
        AuiDomAdapter.Rect rect = AuiDomAdapter.boundingRect(clipEl);
        if (rect == null) return 0;
        return classifyClipZone(cx, rect.left(), rect.width(), allowLeft, allowRight);
    }

    private static void beginClipEdgeDrag(ClipDragMode mode, String id, Object clipEl, Object laneEl,
                                          int axisMax, int startTick, int durTicks, Object mouseEvent) {
        clipDragMode = mode;
        dragClipId = id;
        dragClipEl = clipEl;
        dragLaneEl = laneEl;
        dragAxisMax = axisMax;
        dragClipStartTick = startTick;
        dragClipDurationTicks = Math.max(10, durTicks);
        dragGrabOffsetTick = 0;
        dragStartClientX = AuiDomAdapter.clientX(mouseEvent);
        dragMoved = false;
        dragPendingValue = -1.0D;
    }

    private static void beginClipBodyDrag(ClipDragMode mode, String id, Object clipEl, Object laneEl,
                                          int axisMax, int startTick, int durTicks, Object mouseEvent) {
        int grabOffset = 0;
        double clientX = AuiDomAdapter.clientX(mouseEvent);
        AuiDomAdapter.Rect rect = AuiDomAdapter.boundingRect(laneEl);
        if (Double.isFinite(clientX) && rect != null && rect.width() >= 20.0D) {
            grabOffset = VIEWPORT.fractionToTick(rect.fractionX(clientX)) - startTick;
        }
        clipDragMode = mode;
        dragClipId = id;
        dragClipEl = clipEl;
        dragLaneEl = laneEl;
        dragAxisMax = axisMax;
        dragClipStartTick = startTick;
        dragClipDurationTicks = Math.max(10, durTicks);
        dragGrabOffsetTick = grabOffset;
        dragStartClientX = clientX;
        dragMoved = false;
        dragPendingValue = -1.0D;
    }

    private static void handleClipDragMove(Object doc, Object mouseEvent) {
        if (clipDragMode == ClipDragMode.NONE || dragLaneEl == null || dragClipEl == null) {
            return;
        }
        try {
            double clientX = AuiDomAdapter.clientX(mouseEvent);
            if (!Double.isFinite(clientX)) return;
            // Require intentional 5px pointer travel before activating trim/move so normal clicks never misfire.
            if (!dragMoved && Double.isFinite(dragStartClientX)
                    && Math.abs(clientX - dragStartClientX) < DRAG_THRESHOLD_PX) {
                return;
            }
            AuiDomAdapter.Rect rect = AuiDomAdapter.boundingRect(dragLaneEl);
            if (rect == null || rect.width() < 20.0D) return;
            int rawCursorTick = VIEWPORT.fractionToTick(rect.fractionX(clientX));
            int snapStep = VIEWPORT.zoomLevel() >= 4.0D ? 1 : 5;
            int snappedCursorTick = (int) Math.round(rawCursorTick / (double) snapStep) * snapStep;
            switch (clipDragMode) {
                case FLIGHT_BODY_MOVE, EFFECT_BODY_MOVE, EVENT_BODY_MOVE -> {
                    int proposed = (int) Math.round((rawCursorTick - dragGrabOffsetTick) / (double) snapStep) * snapStep;
                    int nextStart = Math.max(0, Math.min(Math.max(0, dragAxisMax - 10), proposed));
                    if (nextStart == dragClipStartTick && !dragMoved) {
                        return;
                    }
                    dragMoved = true;
                    dragPendingValue = nextStart;
                    double leftPct = Math.max(0.0D, Math.min(98.5D, VIEWPORT.tickToPercent(nextStart)));
                    setInlineStyle(dragClipEl, "left", String.format(Locale.ROOT, "%.2f%%", leftPct));
                    setStatusSafe(doc, "整体拖动 " + dragClipId + " → 起点 t=" + nextStart + "t ("
                            + formatDecimal(nextStart / 20.0D) + "s) · 松开应用");
                }
                case FLIGHT_TRIM_START -> {
                    int endTick = dragClipStartTick + dragClipDurationTicks;
                    int nextStart = Math.max(0, Math.min(endTick - 20, snappedCursorTick));
                    dragMoved = true;
                    dragPendingValue = nextStart;
                    double leftPct = Math.max(0.0D, VIEWPORT.tickToPercent(nextStart));
                    double rightPct = Math.min(100.0D, VIEWPORT.tickToPercent(endTick));
                    setInlineStyle(dragClipEl, "left", String.format(Locale.ROOT, "%.2f%%", leftPct));
                    setInlineStyle(dragClipEl, "width", String.format(Locale.ROOT, "%.2f%%", Math.max(0.8D, rightPct - leftPct)));
                    setStatusSafe(doc, "正交裁切镜头段 " + dragClipId + " 开头 → t=" + nextStart
                            + "t (新时长 " + formatDecimal((endTick - nextStart) / 20.0D) + "s)");
                }
                case EFFECT_TRIM_START -> {
                    int endTick = dragClipStartTick + dragClipDurationTicks;
                    int nextStart = Math.max(0, Math.min(endTick - 10, snappedCursorTick));
                    dragMoved = true;
                    dragPendingValue = nextStart;
                    double leftPct = Math.max(0.0D, VIEWPORT.tickToPercent(nextStart));
                    double rightPct = Math.min(100.0D, VIEWPORT.tickToPercent(endTick));
                    setInlineStyle(dragClipEl, "left", String.format(Locale.ROOT, "%.2f%%", leftPct));
                    setInlineStyle(dragClipEl, "width", String.format(Locale.ROOT, "%.2f%%", Math.max(0.8D, rightPct - leftPct)));
                    setStatusSafe(doc, "裁切背景层 " + dragClipId + " 开头 → t=" + nextStart
                            + "t (新时长 " + (endTick - nextStart) + "t)");
                }
                case FLIGHT_RESIZE -> {
                    int spanTicks = Math.max(20, snappedCursorTick - dragClipStartTick);
                    double sec = Math.max(1.0D, Math.round((spanTicks / 20.0D) * 2.0D) / 2.0D);
                    dragMoved = true;
                    dragPendingValue = sec;
                    double leftPct = Math.max(0.0D, VIEWPORT.tickToPercent(dragClipStartTick));
                    double rightPct = Math.min(100.0D, VIEWPORT.tickToPercent(dragClipStartTick + sec * 20.0D));
                    setInlineStyle(dragClipEl, "width", String.format(Locale.ROOT, "%.2f%%", Math.max(0.8D, rightPct - leftPct)));
                    setStatusSafe(doc, "正交调整镜头段 " + dragClipId + " 时长: " + formatDecimal(sec)
                            + "s (" + Math.round(sec * 20.0D) + "t) · 松开应用");
                }
                case EFFECT_RESIZE -> {
                    int durTicks = Math.max(10, snappedCursorTick - dragClipStartTick);
                    dragMoved = true;
                    dragPendingValue = durTicks;
                    double leftPct = Math.max(0.0D, VIEWPORT.tickToPercent(dragClipStartTick));
                    double rightPct = Math.min(100.0D, VIEWPORT.tickToPercent(dragClipStartTick + durTicks));
                    setInlineStyle(dragClipEl, "width", String.format(Locale.ROOT, "%.2f%%", Math.max(0.8D, rightPct - leftPct)));
                    setStatusSafe(doc, "调整背景层 " + dragClipId + " 持续时长: " + durTicks + "t ("
                            + formatDecimal(durTicks / 20.0D) + "s) · 松开应用");
                }
                case SCALE_KEY_MOVE, BOUNDARY_KEY_MOVE -> {
                    int nextTick = Math.max(0, Math.min(dragAxisMax, snappedCursorTick));
                    if (nextTick == dragClipStartTick && !dragMoved) return;
                    dragMoved = true;
                    dragPendingValue = nextTick;
                    double pct = Math.max(0.8D, Math.min(99.2D, VIEWPORT.tickToPercent(nextTick)));
                    setInlineStyle(dragClipEl, "left", String.format(Locale.ROOT, "%.2f%%", pct));
                    setStatusSafe(doc, "拖拽曲线节点 " + dragClipId + " 时刻: t=" + nextTick + "t ("
                            + formatDecimal(nextTick / 20.0D) + "s) · 松开应用");
                }
                case NONE -> { }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void handleClipDragCommit(Object doc) {
        if (clipDragMode == ClipDragMode.NONE) {
            return;
        }
        ClipDragMode mode = clipDragMode;
        String id = dragClipId;
        double val = dragPendingValue;
        boolean didMove = dragMoved;
        int origStart = dragClipStartTick;
        clipDragMode = ClipDragMode.NONE;
        dragClipId = null;
        dragClipEl = null;
        dragLaneEl = null;
        dragPendingValue = -1.0D;
        dragStartClientX = Double.NaN;
        dragMoved = false;
        if (id == null) {
            return;
        }
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null) {
            return;
        }
        // Plain click (no drag movement) -> clean select / Ctrl+Click cross-track multi-select!
        if (!didMove || val < 0.0D || (mode == ClipDragMode.FLIGHT_BODY_MOVE || mode == ClipDragMode.EFFECT_BODY_MOVE || mode == ClipDragMode.EVENT_BODY_MOVE) && (int) Math.round(val) == origStart) {
            boolean multi = Screen.hasControlDown() || Screen.hasShiftDown();
            if (mode == ClipDragMode.FLIGHT_BODY_MOVE || mode == ClipDragMode.FLIGHT_TRIM_START || mode == ClipDragMode.FLIGHT_RESIZE) {
                if (multi) {
                    seedPrimaryIntoMultiSelection();
                    AuiDirectorHistory.toggleFlightClip(id);
                    ClientDirectorPreview.bumpRevision();
                    setStatusSafe(doc, "已多选 " + AuiDirectorHistory.describeTimelineSelection() + " · Ctrl+C/X/V · Alt+←/→ · Del");
                } else {
                    AuiDirectorHistory.selectOnlyFlightClip(id);
                    AuiFlightPanelController.selectAndPreviewFlightClip(doc, id);
                    switchTabSafe(doc, "flight");
                }
            } else if (mode == ClipDragMode.EFFECT_BODY_MOVE || mode == ClipDragMode.EFFECT_TRIM_START || mode == ClipDragMode.EFFECT_RESIZE) {
                if (multi) {
                    seedPrimaryIntoMultiSelection();
                    AuiDirectorHistory.toggleEffect(id);
                    ClientDirectorPreview.bumpRevision();
                    setStatusSafe(doc, "已多选 " + AuiDirectorHistory.describeTimelineSelection() + " · Ctrl+C/X/V · Alt+←/→ · Del");
                } else {
                    AuiDirectorHistory.selectOnlyEffect(id);
                    ClientDirectorPreview.selectEffect(id);
                    switchTabSafe(doc, "effect");
                }
            } else if (mode == ClipDragMode.EVENT_BODY_MOVE) {
                if (multi) {
                    seedPrimaryIntoMultiSelection();
                    AuiDirectorHistory.toggleEvent(id);
                    ClientDirectorPreview.bumpRevision();
                    setStatusSafe(doc, "已多选 " + AuiDirectorHistory.describeTimelineSelection() + " · Ctrl+C/X/V · Alt+←/→ · Del");
                } else {
                    AuiDirectorHistory.selectOnlyEvent(id);
                    ClientDirectorPreview.selectEvent(id);
                    switchTabSafe(doc, "point");
                }
            } else if (mode == ClipDragMode.SCALE_KEY_MOVE) {
                if (multi) {
                    seedPrimaryIntoMultiSelection();
                    AuiDirectorHistory.toggleScaleKey(id);
                    ClientDirectorPreview.bumpRevision();
                    setStatusSafe(doc, "已多选 " + AuiDirectorHistory.describeTimelineSelection() + " · Ctrl+C/X/V · Alt+←/→ · Del");
                } else {
                    AuiDirectorHistory.selectOnlyScaleKey(id);
                    ClientDirectorPreview.selectScaleKey(id);
                    switchTabSafe(doc, "stage");
                }
            } else if (mode == ClipDragMode.BOUNDARY_KEY_MOVE) {
                if (multi) {
                    seedPrimaryIntoMultiSelection();
                    AuiDirectorHistory.toggleBoundaryKey(id);
                    ClientDirectorPreview.bumpRevision();
                    setStatusSafe(doc, "已多选 " + AuiDirectorHistory.describeTimelineSelection() + " · Ctrl+C/X/V · Alt+←/→ · Del");
                } else {
                    AuiDirectorHistory.selectOnlyBoundaryKey(id);
                    ClientDirectorPreview.selectBoundaryKey(id);
                    switchTabSafe(doc, "stage");
                }
            }
            return;
        }
        switch (mode) {
            case FLIGHT_BODY_MOVE -> AuiFlightPanelController.applyClipStartTick(doc, seg, id, (int) Math.round(val));
            case FLIGHT_TRIM_START -> AuiFlightPanelController.applyClipLeftTrim(doc, seg, id, (int) Math.round(val));
            case FLIGHT_RESIZE -> AuiFlightPanelController.applyDurationSeconds(doc, seg, id, val);
            case EFFECT_BODY_MOVE -> AuiFlightPanelController.applyEffectStartTick(doc, seg, id, (int) Math.round(val));
            case EFFECT_TRIM_START -> AuiFlightPanelController.applyEffectLeftTrim(doc, seg, id, (int) Math.round(val));
            case EFFECT_RESIZE -> AuiFlightPanelController.applyEffectDurationTicks(doc, seg, id, (int) Math.round(val));
            case EVENT_BODY_MOVE -> {
                StageDirectorSpec.EventSpec targetEv = seg.events().stream()
                        .filter(e -> e.id().equals(id)).findFirst().orElse(null);
                if (targetEv != null) {
                    int nextTick = Math.max(0, (int) Math.round(val));
                    ClientDirectorPreview.selectEvent(id);
                    saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(
                                    seg.withEvent(targetEv.withTransform(targetEv.pos(), targetEv.yaw(), targetEv.pitch(), nextTick))),
                            "已移动点位 " + id + " → @" + nextTick + "t");
                }
            }
            case SCALE_KEY_MOVE -> {
                StageDirectorSpec.ScaleKeyframe sk = seg.findScaleKey(id);
                if (sk != null) {
                    int nextTick = (int) Math.round(val);
                    saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withScaleKey(sk.withAtTick(nextTick))),
                            "已移动倍率节点 " + id + " 至 t=" + nextTick + "t");
                }
            }
            case BOUNDARY_KEY_MOVE -> {
                StageDirectorSpec.BoundaryKeyframe bk = seg.findBoundaryKey(id);
                if (bk != null) {
                    int nextTick = (int) Math.round(val);
                    saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withBoundaryKey(bk.withAtTick(nextTick))),
                            "已移动边界节点 " + id + " 至 t=" + nextTick + "t");
                }
            }
            case NONE -> { }
        }
    }

    private static void hydrateStageAutomationForms(Object doc, StageDirectorStatePacket state,
                                                    StageDirectorSpec.Segment seg) throws Exception {
        // 1. Scale automation keyframes
        Object skList = byId(doc, "sk-list");
        StageDirectorSpec.ScaleKeyframe selSk = ClientDirectorPreview.selectedScaleKey();
        if (skList != null) {
            clearChildren(skList);
            for (StageDirectorSpec.ScaleKeyframe sk : seg.scaleKeys()) {
                Object pill = createEl(doc, "button");
                setAttr(pill, "type", "button");
                boolean isSel = selSk != null && selSk.id().equals(sk.id());
                setAttr(pill, "class", isSel ? "btn btn-tab-active" : "btn");
                setTextEl(pill, "×" + formatDecimal(sk.scale()) + " @" + sk.atTick() + "t");
                String skId = sk.id();
                onEvent(pill, "click", () -> {
                    ClientDirectorPreview.selectScaleKey(skId);
                    ClientDirectorPreview.setLocalScrubTick(sk.atTick());
                    sendTransport(StageDirectorActionPacket.TransportOp.PAUSE, seg.id(), sk.atTick());
                    sendTransport(StageDirectorActionPacket.TransportOp.SEEK, seg.id(), sk.atTick());
                });
                append(skList, pill);
            }
        }
        if (selSk != null) {
            setVal(doc, "sk-tick", String.valueOf(selSk.atTick()));
            setVal(doc, "sk-val", formatDecimal(selSk.scale()));
            setVal(doc, "sk-ease", selSk.easing().name().toLowerCase(Locale.ROOT));
        } else {
            setVal(doc, "sk-tick", String.valueOf(ClientDirectorPreview.displayTick()));
            setVal(doc, "sk-val", formatDecimal(seg.lodMovementScale() != null ? seg.lodMovementScale() : state.lodMovementScale()));
            setVal(doc, "sk-ease", "smooth");
        }

        // 3. Boundary automation keyframes
        Object bkList = byId(doc, "bk-list");
        StageDirectorSpec.BoundaryKeyframe selBk = ClientDirectorPreview.selectedBoundaryKey();
        if (bkList != null) {
            clearChildren(bkList);
            for (StageDirectorSpec.BoundaryKeyframe bk : seg.boundaryKeys()) {
                Object pill = createEl(doc, "button");
                setAttr(pill, "type", "button");
                boolean isSel = selBk != null && selBk.id().equals(bk.id());
                setAttr(pill, "class", isSel ? "btn btn-tab-active" : "btn");
                setTextEl(pill, bk.width() + "×" + bk.depth() + "×" + bk.height() + " @" + bk.atTick() + "t");
                String bkId = bk.id();
                onEvent(pill, "click", () -> {
                    ClientDirectorPreview.selectBoundaryKey(bkId);
                    ClientDirectorPreview.setLocalScrubTick(bk.atTick());
                    sendTransport(StageDirectorActionPacket.TransportOp.PAUSE, seg.id(), bk.atTick());
                    sendTransport(StageDirectorActionPacket.TransportOp.SEEK, seg.id(), bk.atTick());
                });
                append(bkList, pill);
            }
        }
        if (selBk != null) {
            setVal(doc, "bk-tick", String.valueOf(selBk.atTick()));
            setVal(doc, "bk-ease", selBk.easing().name().toLowerCase(Locale.ROOT));
            setVal(doc, "bd-w", String.valueOf(selBk.width()));
            setVal(doc, "bd-d", String.valueOf(selBk.depth()));
            setVal(doc, "bd-h", String.valueOf(selBk.height()));
        } else {
            setVal(doc, "bk-tick", String.valueOf(ClientDirectorPreview.displayTick()));
            setVal(doc, "bk-ease", "smooth");
        }
    }

    private static void addScaleKeyAtPlayhead(Object doc, boolean fromToolbar) {
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (seg == null) return;
        int tick = ClientDirectorPreview.displayTick();
        float val = clampMovementScale(parseDoubleSafe(
                getValSafe(doc, fromToolbar ? "tb-move-scale" : "sk-val"), 1.0D));
        StageDirectorSpec.Easing ease = parseEnumOrDefault(
                StageDirectorSpec.Easing.class, getValSafe(doc, "sk-ease"), StageDirectorSpec.Easing.SMOOTH);
        int idx = seg.scaleKeys().size() + 1;
        String id;
        while (true) {
            String cand = "sk_" + idx;
            if (seg.findScaleKey(cand) == null) { id = cand; break; }
            idx++;
        }
        StageDirectorSpec.ScaleKeyframe sk = new StageDirectorSpec.ScaleKeyframe(id, tick, val, ease);
        ClientDirectorPreview.selectScaleKey(id);
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withScaleKey(sk)),
                "已在 @" + tick + "t 打倍率关键帧 ×" + formatDecimal(val) + "（移动倍率轴已展开）");
    }

    private static void saveScaleKeyForm(Object doc) {
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (seg == null) return;
        StageDirectorSpec.ScaleKeyframe cur = ClientDirectorPreview.selectedScaleKey();
        if (cur == null) {
            addScaleKeyAtPlayhead(doc, false);
            return;
        }
        int tick = Math.max(0, parseIntSafe(getValSafe(doc, "sk-tick"), cur.atTick()));
        float val = clampMovementScale(parseDoubleSafe(getValSafe(doc, "sk-val"), cur.scale()));
        StageDirectorSpec.Easing ease = parseEnumOrDefault(
                StageDirectorSpec.Easing.class, getValSafe(doc, "sk-ease"), cur.easing());
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(
                seg.withScaleKey(new StageDirectorSpec.ScaleKeyframe(cur.id(), tick, val, ease))),
                "已保存倍率节点 " + cur.id() + ": ×" + formatDecimal(val) + " @" + tick + "t");
    }

    private static void deleteSelectedScaleKey(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.ScaleKeyframe cur = ClientDirectorPreview.selectedScaleKey();
        if (seg == null || cur == null) {
            setStatusSafe(doc, "当前未选中倍率节点");
            return;
        }
        ClientDirectorPreview.selectScaleKey(null);
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withoutScaleKey(cur.id())),
                "已删除倍率节点: " + cur.id());
    }

    private static void addBoundaryKeyAtPlayhead(Object doc) {
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (seg == null) return;
        int tick = ClientDirectorPreview.displayTick();
        int w = clampHorizBoundary(parseIntSafe(getValSafe(doc, "bd-w"), 60));
        int d = clampHorizBoundary(parseIntSafe(getValSafe(doc, "bd-d"), 60));
        int h = clampHeightBoundary(parseIntSafe(getValSafe(doc, "bd-h"), 18));
        StageDirectorSpec.Easing ease = parseEnumOrDefault(
                StageDirectorSpec.Easing.class, getValSafe(doc, "bk-ease"), StageDirectorSpec.Easing.SMOOTH);
        int idx = seg.boundaryKeys().size() + 1;
        String id;
        while (true) {
            String cand = "bk_" + idx;
            if (seg.findBoundaryKey(cand) == null) { id = cand; break; }
            idx++;
        }
        StageDirectorSpec.BoundaryKeyframe bk = new StageDirectorSpec.BoundaryKeyframe(id, tick, w, d, h, ease);
        ClientDirectorPreview.selectBoundaryKey(id);
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withBoundaryKey(bk)),
                "已在 @" + tick + "t 打边界关键帧 " + w + "×" + d + "×" + h + "（关卡边界轴已展开）");
    }

    private static void saveBoundaryKeyForm(Object doc) {
        StageDirectorSpec.Segment seg = ensureSegmentForEdit(doc);
        if (seg == null) return;
        StageDirectorSpec.BoundaryKeyframe cur = ClientDirectorPreview.selectedBoundaryKey();
        if (cur == null) {
            addBoundaryKeyAtPlayhead(doc);
            return;
        }
        int tick = Math.max(0, parseIntSafe(getValSafe(doc, "bk-tick"), cur.atTick()));
        int w = clampHorizBoundary(parseIntSafe(getValSafe(doc, "bd-w"), cur.width()));
        int d = clampHorizBoundary(parseIntSafe(getValSafe(doc, "bd-d"), cur.depth()));
        int h = clampHeightBoundary(parseIntSafe(getValSafe(doc, "bd-h"), cur.height()));
        StageDirectorSpec.Easing ease = parseEnumOrDefault(
                StageDirectorSpec.Easing.class, getValSafe(doc, "bk-ease"), cur.easing());
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(
                seg.withBoundaryKey(new StageDirectorSpec.BoundaryKeyframe(cur.id(), tick, w, d, h, ease))),
                "已更新边界节点 " + cur.id() + ": " + w + "×" + d + "×" + h + " @" + tick + "t");
    }

    private static void deleteSelectedBoundaryKey(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.BoundaryKeyframe cur = ClientDirectorPreview.selectedBoundaryKey();
        if (seg == null || cur == null) {
            setStatusSafe(doc, "当前未选中边界节点");
            return;
        }
        ClientDirectorPreview.selectBoundaryKey(null);
        saveDirectorSpec(doc, ClientDirectorPreview.spec().withSegment(seg.withoutBoundaryKey(cur.id())),
                "已删除边界节点: " + cur.id());
    }

    private static int clampHorizBoundary(int raw) {
        return Math.max(vibe.liteming.dynamicstage.stage.StageBoundary.MIN_HORIZONTAL_SIZE,
                Math.min(vibe.liteming.dynamicstage.stage.StageBoundary.MAX_HORIZONTAL_SIZE, raw));
    }

    private static int clampHeightBoundary(int raw) {
        return Math.max(vibe.liteming.dynamicstage.stage.StageBoundary.MIN_HEIGHT,
                Math.min(vibe.liteming.dynamicstage.stage.StageBoundary.MAX_HEIGHT, raw));
    }

    private static int timelineDuration(StageDirectorSpec.Segment seg) {
        int max = Math.max(100, seg.durationTicks());
        for (StageDirectorSpec.FlightClip fc : seg.flightClips()) {
            max = Math.max(max, fc.atTick() + fc.durationTicksOrDefault(120));
        }
        for (StageDirectorSpec.BackdropEffectClip fx : seg.backdropEffects()) {
            max = Math.max(max, fx.endTick() + 20);
        }
        for (StageDirectorSpec.EventSpec ev : seg.events()) {
            max = Math.max(max, ev.endTick() + 40);
        }
        return max;
    }

    private static Object createClip(Object doc, String label, String cssClass, double leftPct, double widthPct)
            throws Exception {
        Object clip = createEl(doc, "div");
        setAttr(clip, "class", cssClass);
        setTextEl(clip, label);
        setInlineStyle(clip, "left", String.format(Locale.ROOT, "%.2f%%", Math.max(0.0D, leftPct)));
        setInlineStyle(clip, "width", String.format(Locale.ROOT, "%.2f%%", Math.max(0.8D, widthPct)));
        return clip;
    }

    // ---- Reflection helpers (8 compact primitives) ----

    private static void ensureApiResolved() {
        if (apiChecked) {
            return;
        }
        apiChecked = true;
        try {
            Class<?> screenClass = resolveClass(
                    "com.sighs.apricityui.screen.ApricityScreen",
                    "com.sighs.apricityui.instance.screen.ApricityScreen");
            Class<?> docClass = Class.forName("com.sighs.apricityui.init.Document");
            Class<?> elClass = Class.forName("com.sighs.apricityui.init.Element");

            screenCtor = screenClass.getConstructor(String.class);
            setPauseGame = screenClass.getMethod("setPauseGame", boolean.class);
            setShowDefaultBackground = screenClass.getMethod("setShowDefaultBackground", boolean.class);
            getLinkedDocument = screenClass.getMethod("getLinkedDocument");

            docGetRefreshGeneration = docClass.getMethod("getRefreshGeneration");
            docGetElementById = docClass.getMethod("getElementById", String.class);
            docCreateElement = docClass.getMethod("createElement", String.class);
            try {
                Class<?> posClass = Class.forName("com.sighs.apricityui.layout.Position");
                Class<?> sizeClass = Class.forName("com.sighs.apricityui.layout.Size");
                docGetViewportSize = docClass.getMethod("getViewportSize");
                docScreenToDocPos = docClass.getMethod("screenToDocumentPosition", posClass);
                posCtor = posClass.getConstructor(double.class, double.class);
                posXField = posClass.getField("x");
                posYField = posClass.getField("y");
                sizeWidth = sizeClass.getMethod("width");
                sizeHeight = sizeClass.getMethod("height");
                try {
                    docHitTest = docClass.getMethod("hitTest", posClass);
                    elTagNameField = elClass.getField("tagName");
                } catch (Throwable ignored) {
                    docHitTest = null;
                    elTagNameField = null;
                }
            } catch (Throwable ignored) {
                docGetViewportSize = null;
                docScreenToDocPos = null;
                docHitTest = null;
                elTagNameField = null;
            }

            elSetTextContent = elClass.getMethod("setTextContent", String.class);
            elSetAttribute = elClass.getMethod("setAttribute", String.class, String.class);
            elGetValue = elClass.getMethod("getValue");
            elSetValue = elClass.getMethod("setValue", String.class);
            elAppendChild = elClass.getMethod("appendChild", elClass);
            elRemoveChild = elClass.getMethod("removeChild", elClass);
            elGetChildren = elClass.getMethod("getChildren");
            elSetInlineStyleProperty = elClass.getMethod("setInlineStyleProperty", String.class, String.class);
            elAddEventListener = elClass.getMethod("addEventListener", String.class, Consumer.class);
            try {
                elGetAttribute = elClass.getMethod("getAttribute", String.class);
            } catch (Throwable ignored) {
                elGetAttribute = null;
            }
            try {
                docAddEventListener = docClass.getMethod("addEventListener", String.class, Consumer.class);
            } catch (Throwable ignored) {
                docAddEventListener = null;
            }
            try {
                elGetBoundingClientRect = elClass.getMethod("getBoundingClientRect");
                Class<?> domRectClass = Class.forName("com.sighs.apricityui.init.Element$DOMRect");
                domRectLeftField = domRectClass.getField("left");
                domRectWidthField = domRectClass.getField("width");
                Class<?> mouseEvClass = Class.forName("com.sighs.apricityui.event.MouseEvent");
                mouseEventClientXField = mouseEvClass.getField("clientX");
            } catch (Throwable ignored) {
                elGetBoundingClientRect = null;
                domRectLeftField = null;
                domRectWidthField = null;
                mouseEventClientXField = null;
            }
            try {
                docGetFocusedElement = docClass.getMethod("getFocusedElement");
                docSetFocusedElement = docClass.getMethod("setFocusedElement", elClass);
                Class<?> keyEvClass = Class.forName("com.sighs.apricityui.event.KeyEvent");
                keyEventKeyCodeField = keyEvClass.getField("keyCode");
                keyEventControlField = keyEvClass.getField("controlKey");
                keyEventShiftField = keyEvClass.getField("shiftKey");
                keyEventMetaField = keyEvClass.getField("metaKey");
                keyEventRepeatField = keyEvClass.getField("repeat");
                Class<?> evClass = Class.forName("com.sighs.apricityui.event.Event");
                eventPreventDefault = evClass.getMethod("preventDefault");
                eventTargetField = evClass.getField("target");
            } catch (Throwable ignored) {
                docGetFocusedElement = null;
                docSetFocusedElement = null;
                keyEventKeyCodeField = null;
                keyEventControlField = null;
                keyEventShiftField = null;
                keyEventMetaField = null;
                keyEventRepeatField = null;
                eventPreventDefault = null;
                eventTargetField = null;
            }

            apiAvailable = true;
            LOGGER.info("Dynamic Stage linked ApricityUI Director Studio ({})", screenClass.getName());
        } catch (Throwable t) {
            apiAvailable = false;
            LOGGER.info("ApricityUI not detected or incompatible ({}); AUI Director Studio disabled", t.toString());
        }
    }

    private static Class<?> resolveClass(String... candidates) throws ClassNotFoundException {
        for (String name : candidates) {
            try {
                return Class.forName(name);
            } catch (ClassNotFoundException ignored) {
            }
        }
        throw new ClassNotFoundException(String.join(" / ", candidates));
    }

    @Nullable
    static Object byId(Object doc, String id) throws Exception {
        return docGetElementById.invoke(doc, id);
    }

    static Object createEl(Object doc, String tag) throws Exception {
        return docCreateElement.invoke(doc, tag);
    }

    static void setAttr(Object el, String k, String v) throws Exception {
        elSetAttribute.invoke(el, k, v);
    }

    static void setTextEl(Object el, String text) throws Exception {
        elSetTextContent.invoke(el, text == null ? "" : text);
    }

    static void setText(Object doc, String id, String text) throws Exception {
        Object el = byId(doc, id);
        if (el != null) setTextEl(el, text);
    }

    /** Focus-safe form hydration: skips overwriting an input while the user is actively typing in it. */
    static void setVal(Object doc, String id, String val) throws Exception {
        Object el = byId(doc, id);
        if (el != null && !AuiDomAdapter.isFocused(doc, el)) {
            elSetValue.invoke(el, val == null ? "" : val);
        }
    }

    /** Explicit programmatic value update (used by snap buttons). */
    static void setValForce(Object doc, String id, String val) {
        try {
            Object el = byId(doc, id);
            if (el != null) elSetValue.invoke(el, val == null ? "" : val);
        } catch (Exception ignored) {
        }
    }

    static void setValSafe(Object doc, String id, String val) {
        try {
            setVal(doc, id, val);
        } catch (Exception ignored) {
        }
    }

    static String getVal(Object doc, String id) throws Exception {
        Object el = byId(doc, id);
        return el == null ? "" : getValue(el);
    }

    static String getValSafe(Object doc, String id) {
        try {
            return getVal(doc, id);
        } catch (Exception e) {
            return "";
        }
    }

    private static String getValue(Object el) {
        try {
            Object v = elGetValue.invoke(el);
            return v == null ? "" : v.toString();
        } catch (Exception e) {
            return "";
        }
    }

    static void append(Object parent, Object child) throws Exception {
        elAppendChild.invoke(parent, child);
    }

    static void clearChildren(Object el) throws Exception {
        Object raw = elGetChildren.invoke(el);
        if (raw instanceof List<?> list) {
            for (Object child : List.copyOf(list)) {
                elRemoveChild.invoke(el, child);
            }
        }
    }

    private static void setInlineStyle(Object el, String prop, String value) throws Exception {
        elSetInlineStyleProperty.invoke(el, prop, value);
    }

    static void onClick(Object doc, String id, Runnable handler) throws Exception {
        Object el = byId(doc, id);
        if (el != null) {
            onEvent(el, "click", () -> {
                clearFocusedInput(doc);
                handler.run();
            });
        }
    }

    static void onEvent(Object el, String eventType, Runnable handler) throws Exception {
        onEventWithArg(el, eventType, ignored -> handler.run());
    }

    static void onEventWithArg(Object el, String eventType, Consumer<Object> handler) throws Exception {
        Consumer<Object> listener = ev -> {
            try {
                handler.accept(ev);
            } catch (Throwable t) {
                LOGGER.error("AUI Director Studio action failed on '{}'", eventType, t);
                if (boundDocument != null) {
                    setStatusSafe(boundDocument, "操作失败: " + t.getMessage());
                }
            }
        };
        elAddEventListener.invoke(el, eventType, listener);
    }

    static void setStatus(Object doc, String msg) throws Exception {
        setText(doc, "status-line", msg);
    }

    static void setStatusSafe(Object doc, String msg) {
        try {
            setStatus(doc, msg);
        } catch (Exception ignored) {
        }
    }

    static <E extends Enum<E>> E parseEnumOrDefault(Class<E> enumType, String raw, E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(enumType, raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    static String nonBlankOrDefault(String raw, String fallback) {
        return raw == null || raw.isBlank() ? fallback : raw.trim();
    }

    static int parseIntSafe(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }

    private static long parseLongSafe(String s, long fallback) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return fallback; }
    }

    static double parseDoubleSafe(String s, double fallback) {
        try { return Double.parseDouble(s.trim()); } catch (Exception e) { return fallback; }
    }

    private static double round2(double v) {
        return Math.round(v * 100.0D) / 100.0D;
    }

    static String formatDecimal(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-6D) {
            return String.valueOf((long) Math.rint(v));
        }
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
