package vibe.liteming.dynamicstage.client.observer;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import org.jetbrains.annotations.Nullable;
import vibe.liteming.dynamicstage.client.StageTransitionManager;
import vibe.liteming.dynamicstage.director.StageDirectorTelemetry;
import vibe.liteming.dynamicstage.platform.StagePlatform;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Single-flight, render-thread-synchronized framebuffer screenshot capturer.
 *
 * <p>Hooked directly into {@code GameRenderer.render}:
 * <ul>
 *   <li>{@code hideGui == true}: captures immediately after {@code renderLevel(...)} returns
 *       (Oculus/Voxy/DH/YH danmaku/3D markers complete, before HUD/PauseScreen/overlays).</li>
 *   <li>{@code hideGui == false}: captures at {@code GameRenderer.render} {@code TAIL} (with HUD).</li>
 * </ul>
 * Off-heap {@link NativeImage} is written and closed on a dedicated single-thread IO executor.</p>
 */
public final class StageObserverCapture {

    private static final ExecutorService IO_EXECUTOR = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "DynamicStage-Observer-IO");
        thread.setDaemon(true);
        return thread;
    });

    @Nullable private static volatile PendingCapture pending;
    private static boolean savedHideGuiValid;
    private static boolean savedHideGuiValue;

    private StageObserverCapture() {
    }

    public static Path capturesRoot() {
        return StagePlatform.gameDirectory().resolve("dynamicstage").resolve("captures")
                .toAbsolutePath().normalize();
    }

    public static synchronized CompletableFuture<CaptureResult> request(String runName, String frameName,
                                                                        boolean hideGui, int settleFrames) {
        if (pending != null) {
            return CompletableFuture.failedFuture(new IllegalStateException("capture_in_progress"));
        }
        String safeRun = StageDirectorTelemetry.sanitizeName(runName);
        String safeFrame = StageDirectorTelemetry.sanitizeName(frameName);
        if (!safeFrame.endsWith(".png")) {
            safeFrame = safeFrame + ".png";
        }
        Path root = capturesRoot();
        Path output = root.resolve(safeRun).resolve(safeFrame).normalize();
        if (!output.startsWith(root)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("invalid_capture_path"));
        }
        int settle = Math.max(1, Math.min(30, settleFrames));
        CompletableFuture<CaptureResult> future = new CompletableFuture<>();
        pending = new PendingCapture(output, hideGui, settle, future);
        return future;
    }

    public static void cancelPending(String reason) {
        PendingCapture current = pending;
        pending = null;
        restoreHideGui();
        if (current != null && !current.future.isDone()) {
            current.future.completeExceptionally(new IllegalStateException(reason));
        }
    }

    public static void onRenderHead(boolean renderLevel) {
        PendingCapture current = pending;
        if (current == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        String failure = precheckFailure(mc, renderLevel);
        if (failure != null) {
            pending = null;
            restoreHideGui();
            current.future.completeExceptionally(new IllegalStateException(failure));
            return;
        }
        current.framesRemaining--;
        if (current.hideGui && current.framesRemaining <= 1 && !savedHideGuiValid) {
            savedHideGuiValue = mc.options.hideGui;
            savedHideGuiValid = true;
            mc.options.hideGui = true;
        }
    }

    @Nullable
    private static String precheckFailure(Minecraft mc, boolean renderLevel) {
        if (!renderLevel || mc.level == null) return "no_rendered_level";
        if (StageTransitionManager.active()) return "transition_active";
        if (mc.getMainRenderTarget().width <= 0 || mc.getMainRenderTarget().height <= 0) return "window_minimized";
        return null;
    }

    public static void onAfterRenderLevel() {
        PendingCapture current = pending;
        if (current == null || !current.hideGui || current.framesRemaining > 0) {
            return;
        }
        captureNow(current);
    }

    public static void onRenderTail() {
        PendingCapture current = pending;
        if (current == null || current.hideGui || current.framesRemaining > 0) {
            return;
        }
        captureNow(current);
    }

    private static void captureNow(PendingCapture current) {
        pending = null;
        Minecraft mc = Minecraft.getInstance();
        try {
            if (mc.getMainRenderTarget().width <= 0 || mc.getMainRenderTarget().height <= 0) {
                current.future.completeExceptionally(new IllegalStateException("window_minimized"));
                return;
            }
            dispatchImageWrite(current, Screenshot.takeScreenshot(mc.getMainRenderTarget()));
        } catch (RuntimeException e) {
            current.future.completeExceptionally(e);
        } finally {
            restoreHideGui();
        }
    }

    private static void dispatchImageWrite(PendingCapture current, NativeImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        IO_EXECUTOR.execute(() -> writeAsync(current, image, width, height));
    }

    private static void writeAsync(PendingCapture current, AutoCloseable ownedImage, int width, int height) {
        try {
            Files.createDirectories(current.outputPath.getParent());
            ((NativeImage) ownedImage).writeToFile(current.outputPath);
            current.future.complete(new CaptureResult(current.outputPath, width, height));
        } catch (IOException | RuntimeException e) {
            current.future.completeExceptionally(e);
        } finally {
            try {
                ownedImage.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void restoreHideGui() {
        if (savedHideGuiValid) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.options != null) {
                mc.options.hideGui = savedHideGuiValue;
            }
            savedHideGuiValid = false;
        }
    }

    private static final class PendingCapture {
        private final Path outputPath;
        private final boolean hideGui;
        private int framesRemaining;
        private final CompletableFuture<CaptureResult> future;

        private PendingCapture(Path outputPath, boolean hideGui, int framesRemaining,
                               CompletableFuture<CaptureResult> future) {
            this.outputPath = outputPath;
            this.hideGui = hideGui;
            this.framesRemaining = framesRemaining;
            this.future = future;
        }
    }

    public record CaptureResult(Path path, int width, int height) {
    }
}
