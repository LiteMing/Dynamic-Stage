package vibe.liteming.dynamicstage.client.director;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import vibe.liteming.dynamicstage.client.stage.ClientStageSession;
import vibe.liteming.dynamicstage.network.DynamicStageNetwork;
import vibe.liteming.dynamicstage.network.StageDirectorActionPacket;
import vibe.liteming.dynamicstage.world.StageWorlds;

/** Client keybinds for toggling 3D Director Gizmo mode (G) and opening AUI Director Studio (K). */
public final class DirectorKeybinds {

    public static final String CATEGORY = "key.categories.dynamicstage";
    public static final KeyMapping OPEN_STUDIO = new KeyMapping(
            "key.dynamicstage.open_studio", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, CATEGORY);
    public static final KeyMapping TOGGLE_GIZMO = new KeyMapping(
            "key.dynamicstage.toggle_gizmo", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, CATEGORY);

    private DirectorKeybinds() {
    }

    public static void handleTick() {
        Minecraft mc = Minecraft.getInstance();
        boolean inStage = mc.level != null && mc.player != null && mc.screen == null
                && StageWorlds.isStageLevel(mc.level) && ClientStageSession.active() != null;
        while (OPEN_STUDIO.consumeClick()) {
            if (!inStage) {
                continue;
            }
            if (!mc.player.hasPermissions(2)) {
                mc.player.displayClientMessage(Component.literal("需要 OP 权限才能打开 Stage Director 工作台。"), true);
                continue;
            }
            AuiDirectorEditorBridge.open();
        }
        while (TOGGLE_GIZMO.consumeClick()) {
            if (!inStage) {
                continue;
            }
            if (!mc.player.hasPermissions(2)) {
                continue;
            }
            if (!ClientDirectorPreview.isEnabled()) {
                DynamicStageNetwork.sendDirectorAction(StageDirectorActionPacket.requestState());
                ClientDirectorPreview.setGizmoActive(true);
                mc.player.displayClientMessage(Component.literal("[3D Gizmo] 已开启预览与 3D 抓点模式"), true);
            } else {
                boolean on = ClientDirectorPreview.toggleGizmo();
                mc.player.displayClientMessage(Component.literal(
                        on ? "[3D Gizmo] 已开启 3D 抓点模式 (左键选点/拖轴)" : "[3D Gizmo] 已关闭 3D 抓点模式"), true);
            }
        }
    }
}
