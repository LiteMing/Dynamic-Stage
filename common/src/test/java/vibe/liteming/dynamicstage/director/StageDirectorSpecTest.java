package vibe.liteming.dynamicstage.director;

import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import vibe.liteming.dynamicstage.flight.StageFlightPresets;
import vibe.liteming.dynamicstage.network.StageDirectorActionPacket;
import vibe.liteming.dynamicstage.network.StageDirectorStatePacket;
import vibe.liteming.dynamicstage.stage.StageBoundary;
import vibe.liteming.dynamicstage.stage.StageClientScene;
import vibe.liteming.dynamicstage.stage.StageInstance;
import vibe.liteming.dynamicstage.template.StageTemplate;
import vibe.liteming.dynamicstage.template.StageTemplateSummary;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StageDirectorSpecTest {

    private static StageDirectorSpec sampleDirector() {
        StageDirectorSpec.TriggerSpec box = new StageDirectorSpec.TriggerSpec(
                "room_a", StageDirectorSpec.TriggerSpec.Kind.BOX,
                new Vec3(10, 0, 10), new Vec3(-2, 8, -4), "", 0.0D, "");
        StageDirectorSpec.TriggerSpec plane = new StageDirectorSpec.TriggerSpec(
                "line_1", StageDirectorSpec.TriggerSpec.Kind.PLANE,
                Vec3.ZERO, Vec3.ZERO, "z", 13.5D, ">=");
        StageDirectorSpec.EventSpec spawn = new StageDirectorSpec.EventSpec(
                "wave_1", 20, 3, 15, "", new Vec3(4.5, 6.0, 12.0), 180.0F, 0.0F,
                StageDirectorSpec.EventSpec.Kind.SPAWN_ENTITY, "minecraft:phantom", "",
                StageDirectorSpec.EventSpec.Role.MOB, "", "{}", "");
        StageDirectorSpec.EventSpec cue = new StageDirectorSpec.EventSpec(
                "cue_spell", 60, 1, 0, "line_1", new Vec3(0, 8, 16), 180.0F, 0.0F,
                StageDirectorSpec.EventSpec.Kind.CUE, "", "",
                StageDirectorSpec.EventSpec.Role.MOB, "yh:wave_spell", "{\"spell\":\"demo\"}", "");
        StageDirectorSpec.EventSpec cmd = new StageDirectorSpec.EventSpec(
                "announce", 0, 1, 0, "", new Vec3(0, 5, 0), 0.0F, 0.0F,
                StageDirectorSpec.EventSpec.Kind.COMMAND, "", "",
                StageDirectorSpec.EventSpec.Role.MOB, "", "{}", "say Stage start at {x} {y} {z}");
        StageDirectorSpec.Segment road = new StageDirectorSpec.Segment(
                "road_1", "Road 1", 300, StageDirectorSpec.AdvanceMode.TIMER, 0, "", "boss",
                List.of(new StageDirectorSpec.FlightClip("cam_1", 0, StageDirectorSpec.FlightRef.preset(
                        StageFlightPresets.PresetSpec.defaults(StageFlightPresets.Preset.ROLL_CRUISE),
                        StageClientScene.Transition.FADE, 20))),
                new StageDirectorSpec.MusicSpec("stage1_road", "scene:road^5", "scene:road^5,aggressive^3",
                        60, 15000, 800, true),
                List.of(box, plane),
                List.of(spawn, cue, cmd));
        StageDirectorSpec.Segment boss = new StageDirectorSpec.Segment(
                "boss", "Boss", 0, StageDirectorSpec.AdvanceMode.OBJECTIVE_DEFEATED, 2400, "", "end",
                List.of(new StageDirectorSpec.FlightClip("cam_1", 0, StageDirectorSpec.FlightRef.preset(
                        StageFlightPresets.PresetSpec.defaults(StageFlightPresets.Preset.ORBIT),
                        StageClientScene.Transition.BLUR, 20))),
                new StageDirectorSpec.MusicSpec("stage1_boss", "", "role:boss^5,aggressive^4",
                        80, 15000, 600, true),
                List.of(),
                List.of(new StageDirectorSpec.EventSpec(
                        "boss_spawn", 20, 1, 0, "", new Vec3(0, 8, 18), 180.0F, 0.0F,
                        StageDirectorSpec.EventSpec.Kind.SPAWN_ENTITY, "minecraft:blaze", "",
                        StageDirectorSpec.EventSpec.Role.OBJECTIVE, "", "{}", "")));
        return new StageDirectorSpec(StageDirectorSpec.FORMAT_VERSION, true, List.of(road, boss));
    }

    @Test
    void directorSpecRoundTripsThroughJsonAndTemplateNbt() {
        StageDirectorSpec spec = sampleDirector();
        assertEquals(spec, StageDirectorSpec.fromJson(spec.toJson()));

        StageTemplate template = new StageTemplate(
                "stg_demo", new ResourceLocation("minecraft", "gr"), new BlockPos(11300, 80, 12443),
                new StageBoundary(48, 48, 24, 0x48B8FF), StageClientScene.defaults(6000L, 0L), 4,
                StageTemplate.InstanceMode.SHARED, StageTemplate.LifecyclePolicy.RELEASE_WHEN_EMPTY,
                StageTemplate.CleanupPolicy.FULL, StageTemplate.InteractionPolicy.LOCKED,
                new byte[0], new CompoundTag(), "", BlockPos.ZERO, List.of(), true, spec);
        assertEquals(template, StageTemplate.load(template.save()));
    }

    @Test
    void summaryApplyToPreservesDirectorAcrossBoundaryResize() {
        StageDirectorSpec spec = sampleDirector();
        StageTemplate original = new StageTemplate(
                "stg_demo", new ResourceLocation("dynamicstage", "none"), BlockPos.ZERO,
                new StageBoundary(32, 32, 16, StageBoundary.UNSET_COLOR), StageClientScene.defaults(0L, 0L), 2,
                StageTemplate.InstanceMode.SHARED, StageTemplate.LifecyclePolicy.RELEASE_WHEN_EMPTY,
                StageTemplate.CleanupPolicy.FULL, StageTemplate.InteractionPolicy.ADVENTURE,
                new byte[0], new CompoundTag(), "", BlockPos.ZERO, List.of(), true, spec);

        StageTemplateSummary resized = new StageTemplateSummary(
                "stg_demo", new ResourceLocation("dynamicstage", "none"), BlockPos.ZERO,
                new StageBoundary(64, 64, 32, StageBoundary.UNSET_COLOR), StageClientScene.defaults(0L, 0L), 4,
                StageTemplate.InstanceMode.SHARED, StageTemplate.LifecyclePolicy.RELEASE_WHEN_EMPTY,
                StageTemplate.CleanupPolicy.FULL, StageTemplate.InteractionPolicy.ADVENTURE, "", true);

        StageTemplate updated = resized.applyTo(original);
        assertEquals(spec, updated.director());
        assertEquals(spec, resized.applyTo(original, new byte[0], "").director());
    }

    @Test
    void sharedDirectorTemplateMatchesInstanceEvenAfterSegmentFlightChanges() {
        StageDirectorSpec spec = sampleDirector();
        StageTemplate template = new StageTemplate(
                "stg_shared", new ResourceLocation("dynamicstage", "none"), BlockPos.ZERO,
                new StageBoundary(48, 48, 24, StageBoundary.UNSET_COLOR), StageClientScene.defaults(0L, 0L), 4,
                StageTemplate.InstanceMode.SHARED, StageTemplate.LifecyclePolicy.RELEASE_WHEN_EMPTY,
                StageTemplate.CleanupPolicy.FULL, StageTemplate.InteractionPolicy.LOCKED,
                new byte[0], new CompoundTag(), "", BlockPos.ZERO, List.of(), true, spec);

        StageInstance mutatedFlight = new StageInstance(
                UUID.randomUUID(), "stg_shared", new ResourceLocation("dynamicstage", "none"), BlockPos.ZERO,
                0, 4, new StageBoundary(48, 48, 24, StageBoundary.UNSET_COLOR),
                StageClientScene.defaults(0L, 0L), false, StageTemplate.InteractionPolicy.LOCKED,
                "a".repeat(64), 123, 5000L, 100L);
        assertTrue(template.matches(mutatedFlight));
    }

    @Test
    void confineEntitiesDefaultsTrueRoundTripsAndClampsTeleportedEntity() {
        StageBoundary boundary = new StageBoundary(88, 88, 42, StageBoundary.UNSET_COLOR);
        BlockPos origin = new BlockPos(2048, 64, 0);
        Vec3 farOut = new Vec3(2048 + 90, 20, -120);
        Vec3 clamped = boundary.clampEntity(origin, farOut, 0.7F, 1.8F);
        assertTrue(boundary.bounds(origin).contains(clamped));
        assertTrue(clamped.y >= origin.getY() + 0.09D);

        StageTemplate defaultConfine = new StageTemplate(
                "confine_default", new ResourceLocation("dynamicstage", "none"), BlockPos.ZERO,
                boundary, StageClientScene.defaults(0L, 0L), 1,
                StageTemplate.InstanceMode.PARALLEL, StageTemplate.LifecyclePolicy.RELEASE_WHEN_EMPTY,
                StageTemplate.CleanupPolicy.FULL, StageTemplate.InteractionPolicy.LOCKED,
                new byte[0], new CompoundTag(), "", BlockPos.ZERO, List.of(), true, StageDirectorSpec.EMPTY);
        assertTrue(defaultConfine.confineEntities());

        StageTemplate allowExit = new StageTemplate(
                "confine_off", new ResourceLocation("dynamicstage", "none"), BlockPos.ZERO,
                boundary, StageClientScene.defaults(0L, 0L), 1,
                StageTemplate.InstanceMode.PARALLEL, StageTemplate.LifecyclePolicy.RELEASE_WHEN_EMPTY,
                StageTemplate.CleanupPolicy.FULL, StageTemplate.InteractionPolicy.LOCKED,
                new byte[0], new CompoundTag(), "", BlockPos.ZERO, List.of(), true, false, StageDirectorSpec.EMPTY);
        assertFalse(StageTemplate.load(allowExit.save()).confineEntities());
    }

    @Test
    void triggerMatchingAndDirectorStatePacketRoundTrip() {
        StageDirectorSpec.TriggerSpec box = new StageDirectorSpec.TriggerSpec(
                "b", StageDirectorSpec.TriggerSpec.Kind.BOX,
                new Vec3(5, 0, 5), new Vec3(-5, 10, -5), "", 0, "");
        assertTrue(box.matchesLocal(new Vec3(0, 5, 0)));
        assertFalse(box.matchesLocal(new Vec3(6, 5, 0)));

        StageDirectorSpec.TriggerSpec plane = new StageDirectorSpec.TriggerSpec(
                "p", StageDirectorSpec.TriggerSpec.Kind.PLANE,
                Vec3.ZERO, Vec3.ZERO, "z", 13.5D, ">=");
        assertTrue(plane.matchesLocal(new Vec3(0, 0, 14.0D)));
        assertFalse(plane.matchesLocal(new Vec3(0, 0, 13.0D)));

        StageDirectorSpec spec = sampleDirector();
        StageDirectorStatePacket packet = new StageDirectorStatePacket(
                true, UUID.randomUUID(), "stg_demo", "road_1",
                120, 9999L, true, true, spec.toJson().toString(),
                new ResourceLocation("minecraft", "gr"), new BlockPos(11300, 92, 12443),
                2.5F, StageClientScene.SkyMode.END, 18000L, List.of("scarlet", "my_roll"));
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        StageDirectorStatePacket.encode(packet, buf);
        StageDirectorStatePacket decoded = StageDirectorStatePacket.decode(buf);
        assertEquals(packet, decoded);

        FriendlyByteBuf disabledBuf = new FriendlyByteBuf(Unpooled.buffer());
        StageDirectorStatePacket.encode(StageDirectorStatePacket.disabled(), disabledBuf);
        assertFalse(StageDirectorStatePacket.decode(disabledBuf).enabled());

        // Verify C2S StageDirectorActionPacket GZIP & compact transform roundtrips
        StageDirectorActionPacket save = StageDirectorActionPacket.saveDirector(spec.toJson().toString());
        FriendlyByteBuf saveBuf = new FriendlyByteBuf(Unpooled.buffer());
        StageDirectorActionPacket.encode(save, saveBuf);
        assertTrue(saveBuf.readableBytes() < 32_767, "GZIP director payload must stay well under MC 32KiB C2S limit");
        assertEquals(save, StageDirectorActionPacket.decode(saveBuf));

        StageDirectorActionPacket xform = StageDirectorActionPacket.updateEventTransform(
                "road_1", "wave_1", new Vec3(4.5, 6.0, 12.5), 90.0F, -10.0F, 80);
        FriendlyByteBuf xformBuf = new FriendlyByteBuf(Unpooled.buffer());
        StageDirectorActionPacket.encode(xform, xformBuf);
        assertEquals(xform, StageDirectorActionPacket.decode(xformBuf));

        StageDirectorActionPacket transport = StageDirectorActionPacket.transport(
                StageDirectorActionPacket.TransportOp.PLAY_FROM_HERE, "midboss", 140);
        FriendlyByteBuf trBuf = new FriendlyByteBuf(Unpooled.buffer());
        StageDirectorActionPacket.encode(transport, trBuf);
        assertEquals(transport, StageDirectorActionPacket.decode(trBuf));

        StageDirectorActionPacket scene = StageDirectorActionPacket.updateScene(
                new BlockPos(100, 80, -200), 4.0F, StageClientScene.SkyMode.OVERWORLD, 12000L);
        FriendlyByteBuf scBuf = new FriendlyByteBuf(Unpooled.buffer());
        StageDirectorActionPacket.encode(scene, scBuf);
        assertEquals(scene, StageDirectorActionPacket.decode(scBuf));
    }
}
