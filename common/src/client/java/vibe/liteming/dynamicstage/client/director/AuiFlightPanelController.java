package vibe.liteming.dynamicstage.client.director;

import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import vibe.liteming.dynamicstage.client.lod.StageLodCamera;
import vibe.liteming.dynamicstage.client.stage.ClientStageSession;
import vibe.liteming.dynamicstage.director.StageDirectorSpec;
import vibe.liteming.dynamicstage.flight.StageFlightKeyframes;
import vibe.liteming.dynamicstage.flight.StageFlightPresets;
import vibe.liteming.dynamicstage.network.StageDirectorActionPacket;
import vibe.liteming.dynamicstage.stage.StageClientScene;

import java.util.List;
import java.util.Locale;

/**
 * Dedicated controller for both the multi-clip LOD/CMDCam Flight tab ({@code pane-flight}) and the
 * Backdrop Transitions / Blur Layers tab ({@code pane-effect}) inside the AUI Director Studio.
 */
final class AuiFlightPanelController {

    private static final List<String> MODES = List.of("preset", "keyframes", "library", "clear");
    private static String activeMode = "preset";

    private AuiFlightPanelController() {
    }

    static void bind(Object doc) throws Exception {
        // Multi-clip flight management
        AuiDirectorEditorBridge.onClick(doc, "btn-fl-clip-add", () -> addFlightClipAtPlayhead(doc));
        AuiDirectorEditorBridge.onClick(doc, "btn-fl-clip-del", () -> deleteSelectedFlightClip(doc));
        AuiDirectorEditorBridge.onClick(doc, "btn-fl-snap-start", () -> {
            AuiDirectorEditorBridge.setValSafe(doc, "fl-start-tick", String.valueOf(ClientDirectorPreview.displayTick()));
            StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
            StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
            if (seg != null && clip != null) {
                applyClipStartTick(doc, seg, clip.id(), ClientDirectorPreview.displayTick());
            }
        });

        for (String mode : MODES) {
            AuiDirectorEditorBridge.onClick(doc, "fl-mode-" + mode, () -> switchModeSafe(doc, mode));
        }
        AuiDirectorEditorBridge.onClick(doc, "btn-fl-dur-m5", () -> nudgeDurationSeconds(doc, -5.0D));
        AuiDirectorEditorBridge.onClick(doc, "btn-fl-dur-p5", () -> nudgeDurationSeconds(doc, 5.0D));
        AuiDirectorEditorBridge.onClick(doc, "btn-fl-sync-seg", () -> syncDurationToSegment(doc));

        AuiDirectorEditorBridge.onClick(doc, "btn-fl-save-preset", () -> savePreset(doc));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-from-preset", () -> convertPresetToKeyframes(doc));

        AuiDirectorEditorBridge.onClick(doc, "btn-kf-capture", () -> capturePositionKeyframe(doc, false));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-overwrite", () -> capturePositionKeyframe(doc, true));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-up", () -> moveSelectedKeyframe(doc, -1));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-down", () -> moveSelectedKeyframe(doc, 1));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-equal-time", () -> resetEqualTiming(doc));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-del", () -> deleteSelectedKeyframe(doc));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-snap-tick", () -> applySelectedKeyframeTick(doc, ClientDirectorPreview.displayTick()));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-tick-m5", () -> nudgeSelectedKeyframeTick(doc, -5));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-tick-p5", () -> nudgeSelectedKeyframeTick(doc, 5));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-tick-apply", () -> applySelectedKeyframeTickFromInput(doc));
        AuiDirectorEditorBridge.onClick(doc, "btn-kf-apply", () -> applyKeyframeAndPath(doc));

        AuiDirectorEditorBridge.onClick(doc, "btn-fl-save-library", () -> saveLibrary(doc));
        AuiDirectorEditorBridge.onClick(doc, "btn-fl-save-clear", () -> saveClear(doc));

        // Backdrop effect layer actions (blur / fade out / fade in)
        AuiDirectorEditorBridge.onClick(doc, "btn-fx-add-blur", () ->
                addBackdropEffectAtPlayhead(doc, StageDirectorSpec.BackdropEffectClip.EffectKind.BLUR));
        AuiDirectorEditorBridge.onClick(doc, "btn-fx-add-fadeout", () ->
                addBackdropEffectAtPlayhead(doc, StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_OUT));
        AuiDirectorEditorBridge.onClick(doc, "btn-fx-add-fadein", () ->
                addBackdropEffectAtPlayhead(doc, StageDirectorSpec.BackdropEffectClip.EffectKind.FADE_IN));
        AuiDirectorEditorBridge.onClick(doc, "btn-fx-snap-tick", () -> {
            AuiDirectorEditorBridge.setValForce(doc, "fx-tick", String.valueOf(ClientDirectorPreview.displayTick()));
            saveEffectForm(doc);
        });
        AuiDirectorEditorBridge.onClick(doc, "btn-fx-save", () -> saveEffectForm(doc));
        AuiDirectorEditorBridge.onClick(doc, "btn-fx-del", () -> deleteSelectedEffect(doc));

        // Auto-apply with Undo on change / Enter across Flight, Keyframe & Backdrop Effect forms
        AuiDomAdapter.bindAutoApplyAll(doc, () -> {
            if ("preset".equals(activeMode)) savePreset(doc);
            else if ("keyframes".equals(activeMode)) applyKeyframeAndPath(doc);
            else if ("library".equals(activeMode)) saveLibrary(doc);
            else if ("clear".equals(activeMode)) saveClear(doc);
        }, "fl-start-tick", "fl-dur", "fl-loop", "fl-trans", "fl-trans-ticks");
        AuiDomAdapter.bindAutoApplyAll(doc, () -> {
            if ("preset".equals(activeMode)) savePreset(doc);
        }, "fl-preset", "fl-mag", "fl-yaw", "fl-pitch", "fl-roll");
        AuiDomAdapter.bindAutoApplyAll(doc, () -> {
            if ("keyframes".equals(activeMode)) applyKeyframeAndPath(doc);
        }, "fl-inter", "fl-dtiming", "kf-x", "kf-y", "kf-z", "kf-yaw", "kf-pitch", "kf-roll", "kf-fov");
        AuiDomAdapter.bindAutoApply(doc, "kf-tick", () -> applySelectedKeyframeTickFromInput(doc));
        AuiDomAdapter.bindAutoApply(doc, "fl-library", () -> {
            if ("library".equals(activeMode)) saveLibrary(doc);
        });
        AuiDomAdapter.bindAutoApplyAll(doc, () -> {
            if (ClientDirectorPreview.selectedEffect() != null) saveEffectForm(doc);
        }, "fx-kind", "fx-tick", "fx-dur", "fx-blur", "fx-trans", "fx-trans-ticks");

        applyModeVisibility(doc, activeMode);
    }

    /** Unified track-header '+' handler for dedicated Keyframe Sub-Track (#row-kf). */
    static void quickCaptureKeyframe(Object doc) {
        capturePositionKeyframe(doc, false);
    }

    static void hydrate(Object doc, @Nullable StageDirectorSpec.Segment seg) throws Exception {
        hydrateFlightPanel(doc, seg);
        hydrateEffectPanel(doc, seg);
    }

    private static void hydrateFlightPanel(Object doc, @Nullable StageDirectorSpec.Segment seg) throws Exception {
        // Flight clip selector pills
        Object clipListEl = AuiDirectorEditorBridge.byId(doc, "fl-clip-list");
        List<StageDirectorSpec.FlightClip> clips = seg == null ? List.of() : seg.flightClips();
        StageDirectorSpec.FlightClip selected = ClientDirectorPreview.selectedFlightClip();
        if (selected == null && !clips.isEmpty()) {
            selected = clips.get(0);
            ClientDirectorPreview.selectFlightClip(selected.id());
        }
        if (clipListEl != null) {
            AuiDirectorEditorBridge.clearChildren(clipListEl);
            for (StageDirectorSpec.FlightClip c : clips) {
                Object btn = AuiDirectorEditorBridge.createEl(doc, "button");
                AuiDirectorEditorBridge.setAttr(btn, "type", "button");
                boolean isSel = selected != null && c.id().equals(selected.id());
                AuiDirectorEditorBridge.setAttr(btn, "class", isSel ? "btn btn-tab-active" : "btn");
                AuiDirectorEditorBridge.setTextEl(btn, c.id() + " @" + c.atTick() + "t");
                String clipId = c.id();
                AuiDirectorEditorBridge.onEvent(btn, "click", () -> {
                    selectAndPreviewFlightClip(doc, clipId);
                    try {
                        hydrateFlightPanel(doc, ClientDirectorPreview.currentSegment());
                    } catch (Exception ignored) {
                    }
                });
                AuiDirectorEditorBridge.append(clipListEl, btn);
            }
        }

        StageDirectorSpec.FlightRef fl = selected == null ? null : selected.flight();
        AuiDirectorEditorBridge.setVal(doc, "fl-start-tick", String.valueOf(selected == null ? 0 : selected.atTick()));
        AuiDirectorEditorBridge.setVal(doc, "fl-preset", "roll_cruise");
        AuiDirectorEditorBridge.setVal(doc, "fl-dur", "25");
        AuiDirectorEditorBridge.setVal(doc, "fl-mag", "10");
        AuiDirectorEditorBridge.setVal(doc, "fl-loop", "0");
        AuiDirectorEditorBridge.setVal(doc, "fl-yaw", "0");
        AuiDirectorEditorBridge.setVal(doc, "fl-pitch", "0");
        AuiDirectorEditorBridge.setVal(doc, "fl-roll", "18");
        AuiDirectorEditorBridge.setVal(doc, "fl-trans", "fade");
        AuiDirectorEditorBridge.setVal(doc, "fl-trans-ticks", "16");
        AuiDirectorEditorBridge.setVal(doc, "fl-kf-inter", "hermite");
        AuiDirectorEditorBridge.setVal(doc, "fl-kf-dtiming", "false");

        String targetMode = "preset";
        if (fl != null) {
            AuiDirectorEditorBridge.setVal(doc, "fl-trans", fl.transition().name().toLowerCase(Locale.ROOT));
            AuiDirectorEditorBridge.setVal(doc, "fl-trans-ticks", String.valueOf(fl.transitionTicks()));
            targetMode = fl.kind().name().toLowerCase(Locale.ROOT);
            switch (fl.kind()) {
                case LIBRARY -> AuiDirectorEditorBridge.setVal(doc, "fl-library", fl.flightName());
                case KEYFRAMES -> {
                    if (fl.keyframes() != null) {
                        StageFlightKeyframes.PathSpec kfs = fl.keyframes();
                        AuiDirectorEditorBridge.setVal(doc, "fl-dur", AuiDirectorEditorBridge.formatDecimal(kfs.durationSec()));
                        AuiDirectorEditorBridge.setVal(doc, "fl-loop", String.valueOf(kfs.loop()));
                        AuiDirectorEditorBridge.setVal(doc, "fl-kf-inter", kfs.interpolation());
                        AuiDirectorEditorBridge.setVal(doc, "fl-kf-dtiming", kfs.distanceTiming() ? "true" : "false");
                    }
                }
                case PRESET -> {
                    if (fl.preset() != null) {
                        StageFlightPresets.PresetSpec p = fl.preset();
                        AuiDirectorEditorBridge.setVal(doc, "fl-preset", p.preset().serializedName());
                        AuiDirectorEditorBridge.setVal(doc, "fl-dur", AuiDirectorEditorBridge.formatDecimal(p.durationSec()));
                        AuiDirectorEditorBridge.setVal(doc, "fl-mag", AuiDirectorEditorBridge.formatDecimal(p.magnitude()));
                        AuiDirectorEditorBridge.setVal(doc, "fl-loop", String.valueOf(p.loop()));
                        AuiDirectorEditorBridge.setVal(doc, "fl-yaw", AuiDirectorEditorBridge.formatDecimal(p.yawDeg()));
                        AuiDirectorEditorBridge.setVal(doc, "fl-pitch", AuiDirectorEditorBridge.formatDecimal(p.pitchDeg()));
                        AuiDirectorEditorBridge.setVal(doc, "fl-roll", AuiDirectorEditorBridge.formatDecimal(p.rollDeg()));
                    }
                }
                case CLEAR -> { }
            }
        }
        activeMode = targetMode;
        applyModeVisibility(doc, activeMode);
        hydrateKeyframeList(doc, selected);
    }

    private static void hydrateEffectPanel(Object doc, @Nullable StageDirectorSpec.Segment seg) throws Exception {
        Object listEl = AuiDirectorEditorBridge.byId(doc, "fx-list");
        List<StageDirectorSpec.BackdropEffectClip> effects = seg == null ? List.of() : seg.backdropEffects();
        StageDirectorSpec.BackdropEffectClip sel = ClientDirectorPreview.selectedEffect();
        if (sel == null && !effects.isEmpty()) {
            sel = effects.get(0);
            ClientDirectorPreview.selectEffect(sel.id());
        }
        if (listEl != null) {
            AuiDirectorEditorBridge.clearChildren(listEl);
            for (StageDirectorSpec.BackdropEffectClip fx : effects) {
                Object btn = AuiDirectorEditorBridge.createEl(doc, "button");
                AuiDirectorEditorBridge.setAttr(btn, "type", "button");
                boolean isSel = sel != null && fx.id().equals(sel.id());
                AuiDirectorEditorBridge.setAttr(btn, "class", isSel ? "btn btn-tab-active" : "btn");
                AuiDirectorEditorBridge.setTextEl(btn, fx.id() + " @" + fx.atTick() + "t");
                String fxId = fx.id();
                AuiDirectorEditorBridge.onEvent(btn, "click", () -> {
                    ClientDirectorPreview.selectEffect(fxId);
                    try {
                        hydrateEffectPanel(doc, ClientDirectorPreview.currentSegment());
                    } catch (Exception ignored) {
                    }
                });
                AuiDirectorEditorBridge.append(listEl, btn);
            }
        }
        if (sel == null) {
            AuiDirectorEditorBridge.setVal(doc, "fx-id", "");
            AuiDirectorEditorBridge.setVal(doc, "fx-kind", "blur");
            AuiDirectorEditorBridge.setVal(doc, "fx-tick", String.valueOf(ClientDirectorPreview.displayTick()));
            AuiDirectorEditorBridge.setVal(doc, "fx-dur", "80");
            AuiDirectorEditorBridge.setVal(doc, "fx-blur", "12");
            AuiDirectorEditorBridge.setVal(doc, "fx-trans", "fade");
            AuiDirectorEditorBridge.setVal(doc, "fx-trans-ticks", "16");
            return;
        }
        AuiDirectorEditorBridge.setVal(doc, "fx-id", sel.id());
        AuiDirectorEditorBridge.setVal(doc, "fx-kind", sel.kind().name().toLowerCase(Locale.ROOT));
        AuiDirectorEditorBridge.setVal(doc, "fx-tick", String.valueOf(sel.atTick()));
        AuiDirectorEditorBridge.setVal(doc, "fx-dur", String.valueOf(sel.durationTicks()));
        AuiDirectorEditorBridge.setVal(doc, "fx-blur", AuiDirectorEditorBridge.formatDecimal(sel.blurRadius()));
        AuiDirectorEditorBridge.setVal(doc, "fx-trans", sel.transition().name().toLowerCase(Locale.ROOT));
        AuiDirectorEditorBridge.setVal(doc, "fx-trans-ticks", String.valueOf(sel.transitionTicks()));
    }

    // ---- Multi-clip Flight operations ----

    static void selectAndPreviewFlightClip(Object doc, String clipId) {
        ClientDirectorPreview.selectFlightClip(clipId);
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null) return;
        StageDirectorSpec.FlightClip clip = seg.findFlightClip(clipId);
        if (clip == null) return;
        int curTick = ClientDirectorPreview.displayTick();
        int clipEnd = clip.atTick() + clip.durationTicksOrDefault(120);
        if (curTick < clip.atTick() || curTick >= clipEnd) {
            int targetTick = clip.atTick();
            ClientDirectorPreview.setLocalScrubTick(targetTick);
            AuiDirectorEditorBridge.sendTransport(StageDirectorActionPacket.TransportOp.PAUSE, seg.id(), targetTick);
            AuiDirectorEditorBridge.sendTransport(StageDirectorActionPacket.TransportOp.SEEK, seg.id(), targetTick);
            AuiDirectorEditorBridge.setStatusSafe(doc, "已切换到镜头段 " + clipId + " @" + targetTick + "t 实时预览");
        }
    }

    /** Unified track-header '+' handler for Track 1 (LOD Flight): adds a new flight clip at the playhead. */
    static void quickAddOnFlightTrack(Object doc) {
        addFlightClipAtPlayhead(doc);
    }

    /** Unified track-header '+' handler for Track 2 (Background Blur). */
    static void quickAddBlurLayer(Object doc) {
        addBackdropEffectAtPlayhead(doc, StageDirectorSpec.BackdropEffectClip.EffectKind.BLUR);
    }

    /** Trims a flight clip's left edge (start tick) while keeping its right end & internal keyframes orthogonally fixed. */
    static void applyClipLeftTrim(Object doc, StageDirectorSpec.Segment seg, String clipId, int newAtTick) {
        StageDirectorSpec.FlightClip existing = seg.findFlightClip(clipId);
        if (existing == null) return;
        StageDirectorSpec.FlightRef fl = existing.flight();
        int oldStart = existing.atTick();
        int oldDurTicks = existing.durationTicksOrDefault(200);
        int oldEnd = oldStart + oldDurTicks;
        int clampedStart = Math.max(0, Math.min(oldEnd - 20, newAtTick));
        int deltaTicks = clampedStart - oldStart;
        if (deltaTicks == 0) return;

        StageDirectorSpec.FlightRef updatedRef = fl;
        if (fl.kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES && fl.keyframes() != null) {
            updatedRef = StageDirectorSpec.FlightRef.keyframes(
                    fl.keyframes().withLeftTrimPreservingKeyframeTimes(deltaTicks / 20.0D),
                    fl.transition(), fl.transitionTicks());
        } else if (fl.kind() == StageDirectorSpec.FlightRef.Kind.PRESET && fl.preset() != null) {
            StageFlightPresets.PresetSpec p = fl.preset();
            double newDurSec = Math.max(1.0D, Math.min(600.0D, (oldEnd - clampedStart) / 20.0D));
            updatedRef = StageDirectorSpec.FlightRef.preset(
                    new StageFlightPresets.PresetSpec(p.preset(), newDurSec, p.magnitude(),
                            p.yawDeg(), p.pitchDeg(), p.rollDeg(), p.loop()),
                    fl.transition(), fl.transitionTicks());
        }
        StageDirectorSpec.FlightClip updated = new StageDirectorSpec.FlightClip(clipId, clampedStart, updatedRef);
        ClientDirectorPreview.selectFlightClip(clipId);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withFlightClip(updated)),
                "已正交裁切镜头段 " + clipId + " 开头至 t=" + clampedStart + "t（末尾与内部关键帧保持不动）");
    }

    static void applyEffectLeftTrim(Object doc, StageDirectorSpec.Segment seg, String effectId, int newAtTick) {
        StageDirectorSpec.BackdropEffectClip fx = seg.findBackdropEffect(effectId);
        if (fx == null) return;
        StageDirectorSpec.BackdropEffectClip updated = fx.withTrimmedStart(newAtTick);
        ClientDirectorPreview.selectEffect(effectId);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withBackdropEffect(updated)),
                "已裁切模糊层 " + effectId + " 开头至 t=" + updated.atTick() + "t (时长 " + updated.durationTicks() + "t)");
    }

    private static void addFlightClipAtPlayhead(Object doc) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        int initialTick = Math.max(0, ClientDirectorPreview.displayTick());
        int atTick = initialTick;
        List<StageDirectorSpec.FlightClip> existing = seg.flightClips();
        boolean collides = existing.stream().anyMatch(c -> Math.abs(c.atTick() - initialTick) < 10);
        if (collides && !existing.isEmpty()) {
            StageDirectorSpec.FlightClip last = existing.get(existing.size() - 1);
            atTick = Math.min(StageDirectorSpec.MAX_DURATION_TICKS - 20,
                    last.atTick() + last.durationTicksOrDefault(200));
        }
        String id = nextUniqueClipId(seg, "cam");
        StageDirectorSpec.FlightRef defaultRef = StageDirectorSpec.FlightRef.preset(
                new StageFlightPresets.PresetSpec(StageFlightPresets.Preset.FORWARD, 10.0D, 8.0D, 0.0D, 0.0D, 0.0D, 0),
                StageClientScene.Transition.FADE, 16);
        StageDirectorSpec.FlightClip added = new StageDirectorSpec.FlightClip(id, atTick, defaultRef);
        ClientDirectorPreview.selectFlightClip(id);
        AuiDirectorHistory.selectOnlyFlightClip(id);
        ClientDirectorPreview.setLocalScrubTick(atTick);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withFlightClip(added)),
                "已新增镜头段 " + id + " @" + atTick + "t（默认带 16t fade 切镜转场，可在「镜头」页签切换 blur/instant）");
        AuiDirectorEditorBridge.sendTransport(StageDirectorActionPacket.TransportOp.PAUSE, seg.id(), atTick);
        AuiDirectorEditorBridge.sendTransport(StageDirectorActionPacket.TransportOp.SEEK, seg.id(), atTick);
    }

    private static void deleteSelectedFlightClip(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        if (seg == null || clip == null) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "当前没有可删除的镜头段");
            return;
        }
        ClientDirectorPreview.selectFlightClip(null);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withoutFlightClip(clip.id())),
                "已删除镜头段: " + clip.id());
    }

    static void applyClipStartTick(Object doc, StageDirectorSpec.Segment seg, String clipId, int newAtTick) {
        StageDirectorSpec.FlightClip existing = seg.findFlightClip(clipId);
        if (existing == null) return;
        int clamped = Math.max(0, Math.min(StageDirectorSpec.MAX_DURATION_TICKS, newAtTick));
        StageDirectorSpec.FlightClip updated = existing.withAtTick(clamped);
        ClientDirectorPreview.selectFlightClip(clipId);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withFlightClip(updated)),
                "已调整镜头段 " + clipId + " 起点至 t=" + clamped + "t (" + AuiDirectorEditorBridge.formatDecimal(clamped / 20.0D) + "s)");
    }

    static void applyDurationSeconds(Object doc, StageDirectorSpec.Segment seg, String clipId, double newSec) {
        double clamped = Math.max(1.0D, Math.min(600.0D, Math.round(newSec * 10.0D) / 10.0D));
        AuiDirectorEditorBridge.setValSafe(doc, "fl-dur", AuiDirectorEditorBridge.formatDecimal(clamped));
        StageDirectorSpec.FlightClip clip = seg.findFlightClip(clipId);
        if (clip == null) {
            savePreset(doc);
            return;
        }
        StageDirectorSpec.FlightRef fl = clip.flight();
        StageDirectorSpec.FlightRef updatedRef;
        if (fl.kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES && fl.keyframes() != null) {
            // Orthogonal duration resize: keep every existing keyframe pinned at its exact absolute tick!
            StageFlightKeyframes.PathSpec k = fl.keyframes();
            updatedRef = StageDirectorSpec.FlightRef.keyframes(
                    k.withDurationPreservingKeyframeTimes(clamped),
                    fl.transition(), fl.transitionTicks());
        } else if (fl.kind() == StageDirectorSpec.FlightRef.Kind.PRESET && fl.preset() != null) {
            StageFlightPresets.PresetSpec p = fl.preset();
            updatedRef = StageDirectorSpec.FlightRef.preset(
                    new StageFlightPresets.PresetSpec(p.preset(), clamped, p.magnitude(),
                            p.yawDeg(), p.pitchDeg(), p.rollDeg(), p.loop()),
                    fl.transition(), fl.transitionTicks());
        } else {
            return;
        }
        ClientDirectorPreview.selectFlightClip(clip.id());
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withFlightClip(clip.withFlight(updatedRef))),
                "已正交调整镜头段 " + clip.id() + " 时长: " + AuiDirectorEditorBridge.formatDecimal(clamped)
                        + "s（已有关键帧绝对时刻保持不变）");
    }

    // ---- Backdrop Effect / Transition Layer operations ----

    private static void addBackdropEffectAtPlayhead(Object doc, StageDirectorSpec.BackdropEffectClip.EffectKind kind) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        int atTick = Math.max(0, ClientDirectorPreview.displayTick());
        int dur = (kind == StageDirectorSpec.BackdropEffectClip.EffectKind.BLUR) ? 80 : 30;
        String prefix = switch (kind) {
            case BLUR -> "blur";
            case FADE_OUT -> "fadeout";
            case FADE_IN -> "fadein";
        };
        String id = nextUniqueEffectId(seg, prefix);
        float radius = (kind == StageDirectorSpec.BackdropEffectClip.EffectKind.BLUR) ? 12.0F : 0.0F;
        StageDirectorSpec.BackdropEffectClip fx = new StageDirectorSpec.BackdropEffectClip(
                id, atTick, dur, kind, radius, StageClientScene.Transition.FADE, 16);
        ClientDirectorPreview.selectEffect(id);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withBackdropEffect(fx)),
                "已新增背景层 " + id + " @" + atTick + "t~" + (atTick + dur) + "t（已在「背景模糊」轴显示）");
    }

    private static void saveEffectForm(Object doc) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            String oldId = ClientDirectorPreview.selectedEffectId();
            String id = AuiDirectorEditorBridge.getVal(doc, "fx-id").trim();
            if (id.isEmpty()) {
                id = oldId != null && !oldId.isEmpty() ? oldId : nextUniqueEffectId(seg, "fx");
            }
            StageDirectorSpec.BackdropEffectClip.EffectKind kind = AuiDirectorEditorBridge.parseEnumOrDefault(
                    StageDirectorSpec.BackdropEffectClip.EffectKind.class,
                    AuiDirectorEditorBridge.getVal(doc, "fx-kind"),
                    StageDirectorSpec.BackdropEffectClip.EffectKind.BLUR);
            int atTick = Math.max(0, AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getVal(doc, "fx-tick"), 0));
            int dur = Math.max(4, AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getVal(doc, "fx-dur"), 80));
            float blur = (float) Math.max(0.0D, Math.min(StageClientScene.MAX_BLUR_RADIUS,
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fx-blur"), 12.0D)));
            StageClientScene.Transition trans = AuiDirectorEditorBridge.parseEnumOrDefault(
                    StageClientScene.Transition.class,
                    AuiDirectorEditorBridge.getVal(doc, "fx-trans"),
                    StageClientScene.Transition.FADE);
            int transTicks = trans == StageClientScene.Transition.INSTANT ? 0
                    : Math.max(1, AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getVal(doc, "fx-trans-ticks"), 16));
            StageDirectorSpec.BackdropEffectClip fx = new StageDirectorSpec.BackdropEffectClip(
                    id, atTick, dur, kind, blur, trans, transTicks);
            StageDirectorSpec.Segment base = (oldId != null && !oldId.equals(id)) ? seg.withoutBackdropEffect(oldId) : seg;
            ClientDirectorPreview.selectEffect(id);
            AuiDirectorEditorBridge.saveDirectorSpec(doc,
                    ClientDirectorPreview.spec().withSegment(base.withBackdropEffect(fx)),
                    "已保存过渡层: " + id + " @" + atTick + "t (" + dur + "t)");
        } catch (Exception e) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "过渡层保存失败: " + e.getMessage());
        }
    }

    static void deleteSelectedEffect(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.BackdropEffectClip fx = ClientDirectorPreview.selectedEffect();
        if (seg == null || fx == null) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "当前未选中过渡层");
            return;
        }
        ClientDirectorPreview.selectEffect(null);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withoutBackdropEffect(fx.id())),
                "已删除过渡层: " + fx.id());
    }

    static void applyEffectStartTick(Object doc, StageDirectorSpec.Segment seg, String effectId, int newAtTick) {
        StageDirectorSpec.BackdropEffectClip fx = seg.findBackdropEffect(effectId);
        if (fx == null) return;
        StageDirectorSpec.BackdropEffectClip updated = fx.withAtTick(newAtTick);
        ClientDirectorPreview.selectEffect(effectId);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withBackdropEffect(updated)),
                "已调整过渡层 " + effectId + " 起点至 t=" + updated.atTick() + "t");
    }

    static void applyEffectDurationTicks(Object doc, StageDirectorSpec.Segment seg, String effectId, int newDurTicks) {
        StageDirectorSpec.BackdropEffectClip fx = seg.findBackdropEffect(effectId);
        if (fx == null) return;
        StageDirectorSpec.BackdropEffectClip updated = fx.withDurationTicks(newDurTicks);
        ClientDirectorPreview.selectEffect(effectId);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withBackdropEffect(updated)),
                "已调整过渡层 " + effectId + " 时长为 " + updated.durationTicks() + "t ("
                        + AuiDirectorEditorBridge.formatDecimal(updated.durationTicks() / 20.0D) + "s)");
    }

    // ---- Mode visibility & Keyframe helpers ----

    private static void switchModeSafe(Object doc, String mode) {
        try {
            activeMode = mode;
            applyModeVisibility(doc, mode);
        } catch (Exception ignored) {
        }
    }

    private static void applyModeVisibility(Object doc, String mode) throws Exception {
        for (String m : MODES) {
            Object pill = AuiDirectorEditorBridge.byId(doc, "fl-mode-" + m);
            if (pill != null) {
                AuiDirectorEditorBridge.setAttr(pill, "class", m.equals(mode) ? "btn btn-tab-active" : "btn");
            }
            Object section = AuiDirectorEditorBridge.byId(doc, "fl-sec-" + m);
            if (section != null) {
                AuiDirectorEditorBridge.setAttr(section, "class", m.equals(mode) ? "pane" : "pane pane-hidden");
            }
        }
        Object common = AuiDirectorEditorBridge.byId(doc, "fl-sec-common");
        if (common != null) {
            boolean showCommon = !"clear".equals(mode) && !"library".equals(mode);
            AuiDirectorEditorBridge.setAttr(common, "class", showCommon ? "pane" : "pane pane-hidden");
        }
    }

    private static void hydrateKeyframeList(Object doc, @Nullable StageDirectorSpec.FlightClip clip) throws Exception {
        Object listEl = AuiDirectorEditorBridge.byId(doc, "fl-kf-list");
        if (listEl == null) {
            return;
        }
        AuiDirectorEditorBridge.clearChildren(listEl);
        StageDirectorSpec.FlightRef fl = clip == null ? null : clip.flight();
        StageFlightKeyframes.PathSpec path = (fl != null && fl.kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES)
                ? fl.keyframes() : null;
        if (path == null || path.points().isEmpty()) {
            AuiDirectorEditorBridge.setText(doc, "kf-sel-badge", "尚未创建关键帧：点「+ 插入当前机位」或从预设转换");
            AuiDirectorEditorBridge.setVal(doc, "kf-tick", "0");
            AuiDirectorEditorBridge.setVal(doc, "kf-pct", "0");
            AuiDirectorEditorBridge.setVal(doc, "kf-x", "0");
            AuiDirectorEditorBridge.setVal(doc, "kf-y", "0");
            AuiDirectorEditorBridge.setVal(doc, "kf-z", "0");
            AuiDirectorEditorBridge.setVal(doc, "kf-yaw", "0");
            AuiDirectorEditorBridge.setVal(doc, "kf-pitch", "0");
            AuiDirectorEditorBridge.setVal(doc, "kf-roll", "0");
            AuiDirectorEditorBridge.setVal(doc, "kf-fov", "70");
            return;
        }
        int sel = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), path.points().size() - 1);
        ClientDirectorPreview.setSelectedKeyframeIndex(sel);
        java.util.Set<Integer> multiKfs = AuiDirectorHistory.selectedKeyframeIndices();
        for (int i = 0; i < path.points().size(); i++) {
            Object pill = AuiDirectorEditorBridge.createEl(doc, "button");
            AuiDirectorEditorBridge.setAttr(pill, "type", "button");
            boolean isPicked = (i == sel) || multiKfs.contains(i);
            AuiDirectorEditorBridge.setAttr(pill, "class", isPicked ? "btn btn-tab-active" : "btn");
            AuiDirectorEditorBridge.setTextEl(pill, "#" + (i + 1));
            int idx = i;
            AuiDirectorEditorBridge.onEvent(pill, "click", () -> handleKeyframeClick(doc, clip, path, idx));
            AuiDirectorEditorBridge.append(listEl, pill);
        }
        StageFlightKeyframes.Keyframe kf = path.points().get(sel);
        int kfTick = clip.atTick() + path.tickForKeyframe(sel);
        double pct = path.resolvedTimes()[sel] * 100.0D;
        AuiDirectorEditorBridge.setText(doc, "kf-sel-badge", String.format(Locale.ROOT,
                "选中帧 #%d/%d · %.1f%% (t=%dt · %.1fs)",
                sel + 1, path.points().size(), pct, kfTick, kfTick / 20.0D));
        AuiDirectorEditorBridge.setVal(doc, "kf-tick", String.valueOf(kfTick));
        AuiDirectorEditorBridge.setVal(doc, "kf-pct", AuiDirectorEditorBridge.formatDecimal(pct));
        AuiDirectorEditorBridge.setVal(doc, "kf-x", AuiDirectorEditorBridge.formatDecimal(kf.x()));
        AuiDirectorEditorBridge.setVal(doc, "kf-y", AuiDirectorEditorBridge.formatDecimal(kf.y()));
        AuiDirectorEditorBridge.setVal(doc, "kf-z", AuiDirectorEditorBridge.formatDecimal(kf.z()));
        AuiDirectorEditorBridge.setVal(doc, "kf-yaw", AuiDirectorEditorBridge.formatDecimal(kf.yaw()));
        AuiDirectorEditorBridge.setVal(doc, "kf-pitch", AuiDirectorEditorBridge.formatDecimal(kf.pitch()));
        AuiDirectorEditorBridge.setVal(doc, "kf-roll", AuiDirectorEditorBridge.formatDecimal(kf.roll()));
        AuiDirectorEditorBridge.setVal(doc, "kf-fov", AuiDirectorEditorBridge.formatDecimal(kf.fov()));
    }

    private static void handleKeyframeClick(Object doc, StageDirectorSpec.FlightClip clip,
                                            StageFlightKeyframes.PathSpec path, int idx) {
        if (net.minecraft.client.gui.screens.Screen.hasShiftDown()) {
            int anchor = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), path.points().size() - 1);
            AuiDirectorHistory.selectKeyframeRange(anchor, idx);
            ClientDirectorPreview.setSelectedKeyframeIndex(idx);
            ClientDirectorPreview.bumpRevision();
            AuiDirectorEditorBridge.setStatusSafe(doc,
                    "已连选 " + AuiDirectorHistory.selectedKeyframeIndices().size() + " 个关键帧 (Ctrl+C/X/V 批量复制粘贴 · Del 删除)");
            return;
        }
        if (net.minecraft.client.gui.screens.Screen.hasControlDown()) {
            if (AuiDirectorHistory.selectedKeyframeIndices().isEmpty()) {
                AuiDirectorHistory.selectOnlyKeyframe(
                        Math.min(ClientDirectorPreview.selectedKeyframeIndex(), path.points().size() - 1));
            }
            AuiDirectorHistory.toggleKeyframe(idx);
            ClientDirectorPreview.setSelectedKeyframeIndex(idx);
            ClientDirectorPreview.bumpRevision();
            AuiDirectorEditorBridge.setStatusSafe(doc,
                    "已多选 " + AuiDirectorHistory.selectedKeyframeIndices().size() + " 个关键帧 (Ctrl+C/X/V 批量复制粘贴 · Del 删除)");
            return;
        }
        AuiDirectorHistory.selectOnlyKeyframe(idx);
        selectAndPreviewKeyframe(doc, clip, path, idx);
    }

    static void selectKeyframeFromTimeline(Object doc, String clipId, int idx) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg == null) return;
        StageDirectorSpec.FlightClip clip = seg.findFlightClip(clipId);
        if (clip == null || clip.flight().keyframes() == null) return;
        ClientDirectorPreview.selectFlightClip(clipId);
        activeMode = "keyframes";
        handleKeyframeClick(doc, clip, clip.flight().keyframes(), idx);
    }

    static void applyKeyframeTime(Object doc, StageDirectorSpec.Segment seg, String clipId,
                                  int index, double normalizedTime) {
        StageDirectorSpec.FlightClip clip = seg.findFlightClip(clipId);
        if (clip == null || clip.flight().kind() != StageDirectorSpec.FlightRef.Kind.KEYFRAMES
                || clip.flight().keyframes() == null) {
            return;
        }
        StageFlightKeyframes.PathSpec.ReorderResult res =
                clip.flight().keyframes().withKeyframeTimeReordered(index, normalizedTime);
        StageFlightKeyframes.PathSpec updated = res.path();
        int newIdx = res.newIndex();
        int newTick = clip.atTick() + updated.tickForKeyframe(newIdx);
        double pct = updated.resolvedTimes()[newIdx] * 100.0D;
        ClientDirectorPreview.selectFlightClip(clipId);
        ClientDirectorPreview.setSelectedKeyframeIndex(newIdx);
        AuiDirectorHistory.selectOnlyKeyframe(newIdx);
        StageDirectorSpec.FlightRef ref = StageDirectorSpec.FlightRef.keyframes(
                updated, clip.flight().transition(), clip.flight().transitionTicks());
        String msg = (newIdx != index)
                ? String.format(Locale.ROOT, "已移动并自动重排关键帧: 原 #%d → 新 #%d (%.1f%% · t=%dt)",
                index + 1, newIdx + 1, pct, newTick)
                : String.format(Locale.ROOT, "已调整 %s 关键帧 #%d: %.1f%% (t=%dt · %.1fs)",
                clipId, newIdx + 1, pct, newTick, newTick / 20.0D);
        AuiDirectorEditorBridge.saveDirectorSpec(doc,
                ClientDirectorPreview.spec().withSegment(seg.withFlightClip(clip.withFlight(ref))), msg);
    }

    private static void nudgeSelectedKeyframeTick(Object doc, int deltaTicks) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        if (seg == null || clip == null || clip.flight().keyframes() == null) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "当前镜头段尚未启用 CMDCam 关键帧路径");
            return;
        }
        StageFlightKeyframes.PathSpec path = clip.flight().keyframes();
        int sel = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), path.points().size() - 1);
        int curTick = clip.atTick() + path.tickForKeyframe(sel);
        applySelectedKeyframeTick(doc, Math.max(clip.atTick(), curTick + deltaTicks));
    }

    private static void applySelectedKeyframeTickFromInput(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        if (seg == null || clip == null || clip.flight().keyframes() == null) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "当前镜头段尚未启用 CMDCam 关键帧路径");
            return;
        }
        StageFlightKeyframes.PathSpec path = clip.flight().keyframes();
        int sel = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), path.points().size() - 1);
        int curTick = clip.atTick() + path.tickForKeyframe(sel);
        double curPct = path.resolvedTimes()[sel] * 100.0D;
        int inputTick = AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getValSafe(doc, "kf-tick"), curTick);
        double inputPct = AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getValSafe(doc, "kf-pct"), curPct);
        if (inputTick != curTick) {
            applySelectedKeyframeTick(doc, inputTick);
        } else if (Math.abs(inputPct - curPct) > 0.05D) {
            applyKeyframeTime(doc, seg, clip.id(), sel, Math.max(0.0D, Math.min(1.0D, inputPct / 100.0D)));
        } else {
            applySelectedKeyframeTick(doc, inputTick);
        }
    }

    private static void applySelectedKeyframeTick(Object doc, int targetSegTick) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        if (seg == null || clip == null || clip.flight().keyframes() == null) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "当前镜头段尚未启用 CMDCam 关键帧路径");
            return;
        }
        StageFlightKeyframes.PathSpec path = clip.flight().keyframes();
        int sel = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), path.points().size() - 1);
        double targetSec = Math.max(0.0D, (targetSegTick - clip.atTick()) / 20.0D);
        StageFlightKeyframes.PathSpec.ReorderResult res = path.withKeyframeAtSecReordered(sel, targetSec);
        int newIdx = res.newIndex();
        int finalTick = clip.atTick() + res.path().tickForKeyframe(newIdx);
        double pct = res.path().resolvedTimes()[newIdx] * 100.0D;
        ClientDirectorPreview.setSelectedKeyframeIndex(newIdx);
        AuiDirectorHistory.selectOnlyKeyframe(newIdx);
        saveClipKeyframes(doc, seg, clip, res.path(), String.format(Locale.ROOT,
                "已将关键帧设为 t=%dt (%.1fs · %.1f%% · 编号 #%d)",
                finalTick, finalTick / 20.0D, pct, newIdx + 1));
    }

    private static void resetEqualTiming(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        if (seg == null || clip == null || clip.flight().keyframes() == null) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "当前镜头段尚未启用 CMDCam 关键帧路径");
            return;
        }
        saveClipKeyframes(doc, seg, clip, clip.flight().keyframes().withEqualTiming(),
                "已将 " + clip.id() + " 全部关键帧重置为等分时间间隔");
    }

    private static void selectAndPreviewKeyframe(Object doc, StageDirectorSpec.FlightClip clip,
                                                 StageFlightKeyframes.PathSpec path, int idx) {
        ClientDirectorPreview.setSelectedKeyframeIndex(idx);
        try {
            hydrateKeyframeList(doc, clip);
        } catch (Exception ignored) {
        }
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        if (seg != null) {
            int targetTick = clip.atTick() + path.tickForKeyframe(idx);
            ClientDirectorPreview.setLocalScrubTick(targetTick);
            AuiDirectorEditorBridge.sendTransport(StageDirectorActionPacket.TransportOp.PAUSE, seg.id(), targetTick);
            AuiDirectorEditorBridge.sendTransport(StageDirectorActionPacket.TransportOp.SEEK, seg.id(), targetTick);
            AuiDirectorEditorBridge.setStatusSafe(doc, String.format(Locale.ROOT,
                    "已定位预览 %s 关键帧 #%d (t=%dt / %.1fs)", clip.id(), idx + 1, targetTick, targetTick / 20.0D));
        }
    }

    private static void nudgeDurationSeconds(Object doc, double deltaSec) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        StageDirectorSpec.FlightClip clip = resolveEditableClip(seg, doc);
        double current = AuiDirectorEditorBridge.parseDoubleSafe(
                AuiDirectorEditorBridge.getValSafe(doc, "fl-dur"), currentClipDurationSec(seg, clip));
        double next = Math.max(1.0D, Math.min(600.0D, Math.round((current + deltaSec) * 2.0D) / 2.0D));
        applyDurationSeconds(doc, seg, clip.id(), next);
    }

    private static void syncDurationToSegment(Object doc) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        StageDirectorSpec.FlightClip clip = resolveEditableClip(seg, doc);
        double remainingSec = Math.max(1.0D, Math.min(600.0D, Math.max(20, seg.durationTicks() - clip.atTick()) / 20.0D));
        applyDurationSeconds(doc, seg, clip.id(), remainingSec);
    }

    private static double currentClipDurationSec(StageDirectorSpec.Segment seg, @Nullable StageDirectorSpec.FlightClip clip) {
        if (clip != null) {
            StageDirectorSpec.FlightRef fl = clip.flight();
            if (fl.kind() == StageDirectorSpec.FlightRef.Kind.PRESET && fl.preset() != null) {
                return fl.preset().durationSec();
            }
            if (fl.kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES && fl.keyframes() != null) {
                return fl.keyframes().durationSec();
            }
        }
        return Math.max(1.0D, seg.durationTicks() / 20.0D);
    }

    private static void savePreset(Object doc) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            StageDirectorSpec.FlightClip target = resolveEditableClip(seg, doc);
            int startTick = readStartTick(doc, target.atTick());
            StageClientScene.Transition trans = readTransition(doc);
            int transTicks = readTransitionTicks(doc, trans);
            StageFlightPresets.Preset preset = StageFlightPresets.Preset.parse(
                    AuiDirectorEditorBridge.nonBlankOrDefault(AuiDirectorEditorBridge.getVal(doc, "fl-preset"), "roll_cruise"));
            StageFlightPresets.PresetSpec spec = new StageFlightPresets.PresetSpec(
                    preset,
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-dur"), 25.0D),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-mag"), 10.0D),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-yaw"), 0.0D),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-pitch"), 0.0D),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-roll"), 0.0D),
                    AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getVal(doc, "fl-loop"),
                            preset.closedLoop() ? -1 : 0));
            StageDirectorSpec.FlightClip updated = new StageDirectorSpec.FlightClip(
                    target.id(), startTick, StageDirectorSpec.FlightRef.preset(spec, trans, transTicks));
            ClientDirectorPreview.selectFlightClip(updated.id());
            AuiDirectorEditorBridge.saveDirectorSpec(doc,
                    ClientDirectorPreview.spec().withSegment(seg.withFlightClip(updated)),
                    "已应用预设镜头 " + updated.id() + " @" + startTick + "t (" + AuiDirectorEditorBridge.formatDecimal(spec.durationSec()) + "s)");
        } catch (Exception e) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "预设镜头保存失败: " + e.getMessage());
        }
    }

    private static void saveLibrary(Object doc) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            String libName = AuiDirectorEditorBridge.getVal(doc, "fl-library").trim();
            if (libName.isEmpty()) {
                AuiDirectorEditorBridge.setStatusSafe(doc, "全局 Flight 库为空，请先使用 /dstage flight import 导入");
                return;
            }
            StageDirectorSpec.FlightClip target = resolveEditableClip(seg, doc);
            int startTick = readStartTick(doc, target.atTick());
            StageClientScene.Transition trans = readTransition(doc);
            int transTicks = readTransitionTicks(doc, trans);
            StageDirectorSpec.FlightClip updated = new StageDirectorSpec.FlightClip(
                    target.id(), startTick, StageDirectorSpec.FlightRef.library(libName, trans, transTicks));
            ClientDirectorPreview.selectFlightClip(updated.id());
            AuiDirectorEditorBridge.saveDirectorSpec(doc,
                    ClientDirectorPreview.spec().withSegment(seg.withFlightClip(updated)),
                    "已应用全局库镜头 " + updated.id() + " @" + startTick + "t: " + libName);
        } catch (Exception e) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "库镜头保存失败: " + e.getMessage());
        }
    }

    private static void saveClear(Object doc) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            StageDirectorSpec.FlightClip target = resolveEditableClip(seg, doc);
            int startTick = readStartTick(doc, target.atTick());
            StageClientScene.Transition trans = readTransition(doc);
            int transTicks = readTransitionTicks(doc, trans);
            StageDirectorSpec.FlightClip updated = new StageDirectorSpec.FlightClip(
                    target.id(), startTick, StageDirectorSpec.FlightRef.clear(trans, transTicks));
            ClientDirectorPreview.selectFlightClip(updated.id());
            AuiDirectorEditorBridge.saveDirectorSpec(doc,
                    ClientDirectorPreview.spec().withSegment(seg.withFlightClip(updated)),
                    "已设置 " + updated.id() + " @" + startTick + "t 为停止镜头");
        } catch (Exception e) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "清除镜头失败: " + e.getMessage());
        }
    }

    private static void convertPresetToKeyframes(Object doc) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            StageDirectorSpec.FlightClip target = resolveEditableClip(seg, doc);
            int startTick = readStartTick(doc, target.atTick());
            StageFlightPresets.Preset preset = StageFlightPresets.Preset.parse(
                    AuiDirectorEditorBridge.nonBlankOrDefault(AuiDirectorEditorBridge.getVal(doc, "fl-preset"), "roll_cruise"));
            StageFlightPresets.PresetSpec spec = new StageFlightPresets.PresetSpec(
                    preset,
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-dur"), 25.0D),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-mag"), 10.0D),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-yaw"), 0.0D),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-pitch"), 0.0D),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "fl-roll"), 0.0D),
                    AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getVal(doc, "fl-loop"),
                            preset.closedLoop() ? -1 : 0));
            StageFlightKeyframes.PathSpec converted = StageFlightKeyframes.fromPreset(spec);
            ClientDirectorPreview.setSelectedKeyframeIndex(0);
            activeMode = "keyframes";
            saveClipKeyframes(doc, seg, target.withAtTick(startTick), converted,
                    "已将预设 " + preset.serializedName() + " 转为 " + converted.points().size() + " 个可编辑关键帧");
        } catch (Exception e) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "预设转换失败: " + e.getMessage());
        }
    }

    private static StageFlightKeyframes.Keyframe sampleCurrentAnchorRelativeKeyframe(Object doc) {
        Vec3 offset = currentLodAnchorOffset();
        double dyaw = AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getValSafe(doc, "kf-yaw"), 0.0D);
        double dpitch = AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getValSafe(doc, "kf-pitch"), 0.0D);
        double roll = AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getValSafe(doc, "kf-roll"), 0.0D);
        double fov = AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getValSafe(doc, "kf-fov"), 70.0D);
        return new StageFlightKeyframes.Keyframe(offset.x, offset.y, offset.z, dyaw, dpitch, roll, fov);
    }

    private static Vec3 currentLodAnchorOffset() {
        ClientStageSession.Snapshot session = ClientStageSession.active();
        if (session != null) {
            StageLodCamera.Snapshot lodSnap = StageLodCamera.snapshot();
            if (lodSnap != null) {
                Vec3 anchorCenter = new Vec3(
                        session.lodAnchor().getX() + 0.5D,
                        session.lodAnchor().getY(),
                        session.lodAnchor().getZ() + 0.5D);
                return lodSnap.position().subtract(anchorCenter);
            }
            Vec3 origin = Vec3.atLowerCornerOf(session.stageOrigin());
            Minecraft mc = Minecraft.getInstance();
            Vec3 worldPos = StudioCameraController.isActive()
                    ? StudioCameraController.cameraPos()
                    : (mc.player != null ? mc.player.getEyePosition() : origin);
            return worldPos.subtract(origin);
        }
        return Vec3.ZERO;
    }

    private static void capturePositionKeyframe(Object doc, boolean overwrite) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            StageDirectorSpec.FlightClip target = resolveEditableClip(seg, doc);
            int startTick = readStartTick(doc, target.atTick());
            StageFlightKeyframes.Keyframe captured = sampleCurrentAnchorRelativeKeyframe(doc);
            boolean alreadyKeyframes = target.flight().kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES
                    && target.flight().keyframes() != null;
            if (!alreadyKeyframes) {
                Minecraft mc = Minecraft.getInstance();
                float yaw = StudioCameraController.isActive()
                        ? StudioCameraController.yaw()
                        : (mc.player != null ? mc.player.getYRot() : 0.0F);
                float pitch = StudioCameraController.isActive()
                        ? StudioCameraController.pitch()
                        : (mc.player != null ? mc.player.getXRot() : 0.0F);
                Vec3 fwd = StudioCameraController.forwardVec(yaw, pitch);
                double durSec = AuiDirectorEditorBridge.parseDoubleSafe(
                        AuiDirectorEditorBridge.getValSafe(doc, "fl-dur"),
                        Math.max(10.0D, seg.durationTicks() / 20.0D));
                int loop = AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getValSafe(doc, "fl-loop"), 0);
                String inter = AuiDirectorEditorBridge.nonBlankOrDefault(
                        AuiDirectorEditorBridge.getValSafe(doc, "fl-kf-inter"), "hermite");
                boolean dTiming = "true".equalsIgnoreCase(AuiDirectorEditorBridge.getValSafe(doc, "fl-kf-dtiming"));
                StageFlightKeyframes.PathSpec fresh = StageFlightKeyframes.PathSpec.starterFrom(
                        captured, fwd.x * 24.0D, fwd.y * 24.0D, fwd.z * 24.0D, durSec, loop, inter, dTiming);
                ClientDirectorPreview.setSelectedKeyframeIndex(1);
                activeMode = "keyframes";
                saveClipKeyframes(doc, seg, target.withAtTick(startTick), fresh,
                        "已为 " + target.id() + " 建立 CMDCam 路径 (#1 起点 / #2 前推24格)");
                return;
            }
            StageFlightKeyframes.PathSpec base = target.flight().keyframes();
            int sel = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), base.points().size() - 1);
            if (overwrite) {
                StageFlightKeyframes.Keyframe existing = base.points().get(sel);
                StageFlightKeyframes.Keyframe updatedKf = existing.withPosition(captured.x(), captured.y(), captured.z());
                saveClipKeyframes(doc, seg, target.withAtTick(startTick), base.withReplaced(sel, updatedKf),
                        "已用当前 LOD 机位覆盖关键帧 #" + (sel + 1));
            } else {
                if (base.points().size() >= StageFlightKeyframes.MAX_KEYFRAMES) {
                    AuiDirectorEditorBridge.setStatusSafe(doc, "最多支持 " + StageFlightKeyframes.MAX_KEYFRAMES + " 个关键帧");
                    return;
                }
                int playheadTick = ClientDirectorPreview.displayTick();
                double targetSec = Math.max(0.0D, (playheadTick - startTick) / 20.0D);
                StageFlightKeyframes.PathSpec.BatchInsertResult res = base.withInsertedAtSec(targetSec, captured);
                int newIdx = res.insertedIndices().isEmpty() ? sel : res.insertedIndices().get(0);
                ClientDirectorPreview.setSelectedKeyframeIndex(newIdx);
                AuiDirectorHistory.selectOnlyKeyframe(newIdx);
                int placedTick = startTick + res.path().tickForKeyframe(newIdx);
                saveClipKeyframes(doc, seg, target.withAtTick(startTick), res.path(),
                        "已在播放头 @" + placedTick + "t 插入关键帧 #" + (newIdx + 1)
                                + " (共 " + res.path().points().size() + " 帧，旧节点位置未变)");
            }
        } catch (Exception e) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "捕获关键帧失败: " + e.getMessage());
        }
    }

    private static void moveSelectedKeyframe(Object doc, int delta) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        if (seg == null || clip == null || clip.flight().keyframes() == null) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "当前镜头段尚未启用 CMDCam 关键帧路径");
            return;
        }
        StageFlightKeyframes.PathSpec path = clip.flight().keyframes();
        int sel = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), path.points().size() - 1);
        int next = sel + delta;
        if (next < 0 || next >= path.points().size()) {
            return;
        }
        ClientDirectorPreview.setSelectedKeyframeIndex(next);
        saveClipKeyframes(doc, seg, clip, path.withMoved(sel, delta), "已将关键帧移至 #" + (next + 1));
    }

    static boolean hasEditableKeyframes() {
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        return clip != null && clip.flight().kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES
                && clip.flight().keyframes() != null
                && !clip.flight().keyframes().points().isEmpty();
    }

    static boolean copySelectedKeyframe(Object doc) {
        if (!hasEditableKeyframes()) return false;
        StageFlightKeyframes.PathSpec path = ClientDirectorPreview.selectedFlightClip().flight().keyframes();
        List<StageFlightKeyframes.PathSpec.TimedKeyframe> picked = resolveSelectedTimedKeyframes(path);
        AuiDirectorHistory.copyTimedKeyframes(picked);
        AuiDirectorEditorBridge.setStatusSafe(doc,
                "已复制 " + picked.size() + " 个关键帧（保留相对时间差）· 移至目标时间点按 Ctrl+V 粘贴");
        return true;
    }

    static boolean cutSelectedKeyframe(Object doc) {
        if (!hasEditableKeyframes()) return false;
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        StageFlightKeyframes.PathSpec path = clip.flight().keyframes();
        java.util.List<Integer> indices = resolveSelectedKeyframeIndices(path);
        List<StageFlightKeyframes.PathSpec.TimedKeyframe> picked = resolveSelectedTimedKeyframes(path);
        AuiDirectorHistory.copyTimedKeyframes(picked);
        if (path.points().size() - indices.size() < 2) {
            AuiDirectorEditorBridge.setStatusSafe(doc,
                    "已复制 " + picked.size() + " 个关键帧（路径至少需保留 2 帧，未删除）");
            return true;
        }
        int nextSel = Math.max(0, indices.get(0) - 1);
        ClientDirectorPreview.setSelectedKeyframeIndex(nextSel);
        AuiDirectorHistory.selectOnlyKeyframe(nextSel);
        saveClipKeyframes(doc, seg, clip, path.withRemovedIndices(indices),
                "已剪切 " + indices.size() + " 个关键帧 (Ctrl+V 在播放头粘贴 / Ctrl+Z 撤销)");
        return true;
    }

    static boolean pasteKeyframe(Object doc) {
        List<StageFlightKeyframes.PathSpec.TimedKeyframe> copied = AuiDirectorHistory.clipboardTimedKeyframes();
        if (copied.isEmpty() || !hasEditableKeyframes()) return false;
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        StageFlightKeyframes.PathSpec path = clip.flight().keyframes();
        if (path.points().size() >= StageFlightKeyframes.MAX_KEYFRAMES) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "最多支持 " + StageFlightKeyframes.MAX_KEYFRAMES + " 个关键帧");
            return true;
        }
        int playheadTick = ClientDirectorPreview.displayTick();
        double baseSec = Math.max(0.0D, (playheadTick - clip.atTick()) / 20.0D);
        StageFlightKeyframes.PathSpec.BatchInsertResult res = path.withPastedAtSec(baseSec, copied);
        List<Integer> newIndices = res.insertedIndices();
        if (!newIndices.isEmpty()) {
            AuiDirectorHistory.clearKeyframeSelection();
            for (int idx : newIndices) {
                AuiDirectorHistory.toggleKeyframe(idx);
            }
            ClientDirectorPreview.setSelectedKeyframeIndex(newIndices.get(0));
        }
        saveClipKeyframes(doc, seg, clip, res.path(),
                "已在播放头 @" + playheadTick + "t 按相对间距部署 " + newIndices.size()
                        + " 个关键帧（旧节点位置未变）");
        return true;
    }

    static void deleteSelectedKeyframe(Object doc) {
        StageDirectorSpec.Segment seg = ClientDirectorPreview.currentSegment();
        StageDirectorSpec.FlightClip clip = ClientDirectorPreview.selectedFlightClip();
        if (seg == null || clip == null || clip.flight().keyframes() == null) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "当前镜头段尚未启用 CMDCam 关键帧路径");
            return;
        }
        StageFlightKeyframes.PathSpec path = clip.flight().keyframes();
        java.util.List<Integer> indices = resolveSelectedKeyframeIndices(path);
        if (path.points().size() - indices.size() < 2) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "CMDCam 路径至少需要保留 2 个关键帧");
            return;
        }
        int nextSel = Math.max(0, indices.get(0) - 1);
        ClientDirectorPreview.setSelectedKeyframeIndex(nextSel);
        AuiDirectorHistory.selectOnlyKeyframe(nextSel);
        saveClipKeyframes(doc, seg, clip, path.withRemovedIndices(indices),
                "已删除 " + indices.size() + " 个关键帧");
    }

    private static java.util.List<Integer> resolveSelectedKeyframeIndices(StageFlightKeyframes.PathSpec path) {
        java.util.List<Integer> valid = new java.util.ArrayList<>();
        for (int idx : AuiDirectorHistory.selectedKeyframeIndices()) {
            if (idx >= 0 && idx < path.points().size()) {
                valid.add(idx);
            }
        }
        if (valid.isEmpty()) {
            valid.add(Math.min(ClientDirectorPreview.selectedKeyframeIndex(), path.points().size() - 1));
        }
        return valid;
    }

    private static List<StageFlightKeyframes.PathSpec.TimedKeyframe> resolveSelectedTimedKeyframes(
            StageFlightKeyframes.PathSpec path) {
        java.util.List<Integer> indices = resolveSelectedKeyframeIndices(path);
        double[] times = path.resolvedTimes();
        double firstSec = times[indices.get(0)] * path.durationSec();
        java.util.List<StageFlightKeyframes.PathSpec.TimedKeyframe> out = new java.util.ArrayList<>(indices.size());
        for (int idx : indices) {
            double offsetSec = Math.max(0.0D, times[idx] * path.durationSec() - firstSec);
            out.add(new StageFlightKeyframes.PathSpec.TimedKeyframe(path.points().get(idx), offsetSec));
        }
        return out;
    }

    private static void applyKeyframeAndPath(Object doc) {
        StageDirectorSpec.Segment seg = AuiDirectorEditorBridge.ensureSegmentForEdit(doc);
        if (seg == null) return;
        try {
            StageDirectorSpec.FlightClip target = resolveEditableClip(seg, doc);
            int startTick = readStartTick(doc, target.atTick());
            StageFlightKeyframes.PathSpec base = resolveOrInitKeyframes(target);
            int sel = Math.min(ClientDirectorPreview.selectedKeyframeIndex(), base.points().size() - 1);
            StageFlightKeyframes.Keyframe cur = base.points().get(sel);
            StageFlightKeyframes.Keyframe edited = new StageFlightKeyframes.Keyframe(
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "kf-x"), cur.x()),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "kf-y"), cur.y()),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "kf-z"), cur.z()),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "kf-yaw"), cur.yaw()),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "kf-pitch"), cur.pitch()),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "kf-roll"), cur.roll()),
                    AuiDirectorEditorBridge.parseDoubleSafe(AuiDirectorEditorBridge.getVal(doc, "kf-fov"), cur.fov()),
                    cur.time());
            double newDurSec = AuiDirectorEditorBridge.parseDoubleSafe(
                    AuiDirectorEditorBridge.getVal(doc, "fl-dur"), base.durationSec());
            StageFlightKeyframes.PathSpec replaced = base.withReplaced(sel, edited);
            if (Math.abs(newDurSec - base.durationSec()) > 1.0E-4D) {
                replaced = replaced.withDurationPreservingKeyframeTimes(newDurSec);
            }
            StageFlightKeyframes.PathSpec updated = replaced.withSettings(
                    replaced.durationSec(),
                    AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getVal(doc, "fl-loop"), base.loop()),
                    AuiDirectorEditorBridge.nonBlankOrDefault(AuiDirectorEditorBridge.getVal(doc, "fl-kf-inter"), base.interpolation()),
                    "true".equalsIgnoreCase(AuiDirectorEditorBridge.getVal(doc, "fl-kf-dtiming")));
            // Also honor edited kf-tick if the user typed a specific tick before clicking Apply.
            int oldTick = startTick + base.tickForKeyframe(sel);
            int typedTick = AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getValSafe(doc, "kf-tick"), oldTick);
            int finalSel = sel;
            if (typedTick != oldTick) {
                double targetSec = Math.max(0.0D, (typedTick - startTick) / 20.0D);
                StageFlightKeyframes.PathSpec.ReorderResult res = updated.withKeyframeAtSecReordered(sel, targetSec);
                updated = res.path();
                finalSel = res.newIndex();
                ClientDirectorPreview.setSelectedKeyframeIndex(finalSel);
                AuiDirectorHistory.selectOnlyKeyframe(finalSel);
            }
            activeMode = "keyframes";
            saveClipKeyframes(doc, seg, target.withAtTick(startTick), updated,
                    "已保存 " + target.id() + " 关键帧 #" + (finalSel + 1)
                            + " (t=" + (startTick + updated.tickForKeyframe(finalSel)) + "t) 与路径参数");
        } catch (Exception e) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "关键帧保存失败: " + e.getMessage());
        }
    }

    private static StageDirectorSpec.FlightClip resolveEditableClip(StageDirectorSpec.Segment seg, Object doc) {
        StageDirectorSpec.FlightClip sel = ClientDirectorPreview.selectedFlightClip();
        if (sel != null && seg.findFlightClip(sel.id()) != null) {
            return sel;
        }
        List<StageDirectorSpec.FlightClip> clips = seg.flightClips();
        if (!clips.isEmpty()) {
            ClientDirectorPreview.selectFlightClip(clips.get(0).id());
            return clips.get(0);
        }
        int startTick = readStartTick(doc, 0);
        StageDirectorSpec.FlightRef def = StageDirectorSpec.FlightRef.preset(
                StageFlightPresets.PresetSpec.defaults(StageFlightPresets.Preset.FORWARD),
                StageClientScene.Transition.FADE, 16);
        StageDirectorSpec.FlightClip created = new StageDirectorSpec.FlightClip("cam_1", startTick, def);
        ClientDirectorPreview.selectFlightClip(created.id());
        return created;
    }

    private static StageFlightKeyframes.PathSpec resolveOrInitKeyframes(StageDirectorSpec.FlightClip clip) {
        if (clip.flight().kind() == StageDirectorSpec.FlightRef.Kind.KEYFRAMES && clip.flight().keyframes() != null) {
            return clip.flight().keyframes();
        }
        if (clip.flight().kind() == StageDirectorSpec.FlightRef.Kind.PRESET && clip.flight().preset() != null) {
            try {
                return StageFlightKeyframes.fromPreset(clip.flight().preset());
            } catch (Exception ignored) {
            }
        }
        return StageFlightKeyframes.PathSpec.defaults();
    }

    private static void saveClipKeyframes(Object doc, StageDirectorSpec.Segment seg,
                                          StageDirectorSpec.FlightClip clip,
                                          StageFlightKeyframes.PathSpec path, String msg) {
        try {
            StageClientScene.Transition trans = readTransition(doc);
            int transTicks = readTransitionTicks(doc, trans);
            StageDirectorSpec.FlightClip updated = clip.withFlight(
                    StageDirectorSpec.FlightRef.keyframes(path, trans, transTicks));
            ClientDirectorPreview.selectFlightClip(updated.id());
            AuiDirectorEditorBridge.saveDirectorSpec(doc,
                    ClientDirectorPreview.spec().withSegment(seg.withFlightClip(updated)), msg);
        } catch (Exception e) {
            AuiDirectorEditorBridge.setStatusSafe(doc, "CMDCam 路径保存失败: " + e.getMessage());
        }
    }

    private static String nextUniqueClipId(StageDirectorSpec.Segment seg, String prefix) {
        int idx = seg.flightClips().size() + 1;
        while (true) {
            String candidate = prefix + "_" + idx;
            if (seg.findFlightClip(candidate) == null) return candidate;
            idx++;
        }
    }

    private static String nextUniqueEffectId(StageDirectorSpec.Segment seg, String prefix) {
        int idx = seg.backdropEffects().size() + 1;
        while (true) {
            String candidate = prefix + "_" + idx;
            if (seg.findBackdropEffect(candidate) == null) return candidate;
            idx++;
        }
    }

    private static int readStartTick(Object doc, int fallback) {
        return Math.max(0, Math.min(StageDirectorSpec.MAX_DURATION_TICKS,
                AuiDirectorEditorBridge.parseIntSafe(AuiDirectorEditorBridge.getValSafe(doc, "fl-start-tick"), fallback)));
    }

    private static StageClientScene.Transition readTransition(Object doc) {
        return AuiDirectorEditorBridge.parseEnumOrDefault(
                StageClientScene.Transition.class,
                AuiDirectorEditorBridge.getValSafe(doc, "fl-trans"),
                StageClientScene.Transition.FADE);
    }

    private static int readTransitionTicks(Object doc, StageClientScene.Transition trans) {
        return trans == StageClientScene.Transition.INSTANT ? 0
                : Math.max(2, AuiDirectorEditorBridge.parseIntSafe(
                        AuiDirectorEditorBridge.getValSafe(doc, "fl-trans-ticks"), 16));
    }
}
