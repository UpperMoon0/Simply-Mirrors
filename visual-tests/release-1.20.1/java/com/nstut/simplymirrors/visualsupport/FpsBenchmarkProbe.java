package com.nstut.simplymirrors.visualsupport;

import com.nstut.simplymirrors.client.MirrorRenderer;
import com.nstut.simplymirrors.visualsupport.ShaderProbe;
import com.nstut.simplymirrors.visualsupport.VisualCapture;
import com.nstut.simplymirrors.visualsupport.VisualScene;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import static org.lwjgl.opengl.GL33.*;

/**
 * Test-only real Minecraft frame-cadence sampler, invoked after rendered frames.
 * Measures end-to-end frame intervals, not synthetic compositor or server TPS.
 * No measurements are made while the test client changes its world fixture.
 */
public final class FpsBenchmarkProbe {
    private static final long WARMUP_NS = 8_000_000_000L;
    private static final long MEASURE_NS = 15_000_000_000L;
    private static final List<Long> durations = new ArrayList<Long>();
    private static final List<Long> reflectionPasses = new ArrayList<Long>();
    private static int scene = -1;
    private static long entered, lastFrame, lastPasses;
    private static long[] initialCoverage;
    private static boolean research, paired, trackReuse;
    private static long[] reuseStart;
    private static long[] counters() throws Exception {
        Object cache=MirrorRenderer.class.getField("REUSE").get(null);
        var type=cache.getClass();
        var field=MirrorRenderer.class.getDeclaredField("COMPOSITE");
        field.setAccessible(true);
        Object renderer=field.get(null);
        return new long[]{type.getField("hits").getLong(cache),type.getField("turns").getLong(cache),
                renderer.getClass().getField("hybridFrames").getLong(renderer)};
    }
    private static boolean finished;
    private static boolean relocated;

    private FpsBenchmarkProbe() { }

    public static void prepareWindow(Minecraft mc) {
        // Keep the benchmark on the current GPU without obscuring the user's screen.
        // The GLFW window remains non-minimized, and actual shader passes still run.
        if (!relocated && Boolean.getBoolean("simplymirrors.fpsOffscreen")) {
            long handle = mc.getWindow().getWindow();
            // Windows may subtract decorations from the requested framebuffer size.
            int nativeWidth = Integer.getInteger("simplymirrors.fpsExpectedWidth", 0);
            int nativeHeight = Integer.getInteger("simplymirrors.fpsExpectedHeight", 0);
            if (nativeWidth > 0 && nativeHeight > 0) {
                GLFW.glfwSetWindowAttrib(handle, GLFW.GLFW_DECORATED, GLFW.GLFW_FALSE);
                GLFW.glfwSetWindowSize(handle, nativeWidth, nativeHeight);
            }
            GLFW.glfwSetWindowPos(handle, -15000, -15000);
            relocated = true;
        }
        mc.options.enableVsync().set(false);
        mc.getWindow().updateVsync(false);
    }

    private static long[] coverageCounters() {
        try {
            Class<?> kind = Class.forName("com.nstut.simplymirrors.client.ReflectionScissor", false,
                    MirrorRenderer.class.getClassLoader());
            var applied = kind.getDeclaredField("clipped");
            var fallback = kind.getDeclaredField("skipped");
            if (!applied.trySetAccessible() || !fallback.trySetAccessible()) return null;
            return new long[] {Integer.toUnsignedLong(applied.getInt(null)), Integer.toUnsignedLong(fallback.getInt(null))};
        } catch (ReflectiveOperationException | SecurityException unavailable) {
            // Older released binaries have no such class. Keep this diagnostic optional.
            return null;
        }
    }

    private static String coverageDelta(long[] end) {
        if (initialCoverage == null || end == null) return "null";
        return "{\"applied\":" + ((end[0] - initialCoverage[0]) & 0xffffffffL)
                + ",\"fallback\":" + ((end[1] - initialCoverage[1]) & 0xffffffffL) + "}";
    }

    public static void tick(Minecraft mc) throws Exception {
        Path home = mc.gameDirectory.toPath();
        int requested = VisualScene.index(home);
        if (requested < 0) return;
        if (requested == 6) {
            mc.stop();
            return;
        }
        // Encode trial number in the tens digit to support alternating repeated rounds.
        int kind = requested % 10;
        if (requested < 7 || (kind != 4 && kind != 5 && kind != 7 && kind != 8 && kind != 9))
            throw new IllegalStateException("Unknown performance scenario: " + requested);

        long now = System.nanoTime();
        if (scene != requested) {
            research=Files.exists(home.resolve("reflection-research.flag"));
            paired=Files.exists(home.resolve("paired-yaw.flag"));
            trackReuse=research || Files.exists(home.resolve("paired-reuse.flag"));
            if(paired && mc.options.renderDistance().get()!=12)
                throw new IllegalStateException("Expected a 12 chunk view distance");
            reuseStart=null;
            scene = requested;
            entered = now;
            lastFrame = 0;
            lastPasses = MirrorRenderer.completedPasses;
            initialCoverage = coverageCounters();
            finished = false;
            durations.clear();
            reflectionPasses.clear();
            System.out.println("SIMPLY_MIRRORS_FPS_STAGE scenario=" + scene);
        }

        // All static stages share a fixed pose; the moving stage uses the same continuous path in both arms.
        double[] eye = VisualScene.eye(0);
        double x = eye[0], y = eye[1] - 1.62, z = eye[2];
        final double phase = (now - entered) / 1e9 * Math.PI / 2;
        // End on the same pose for image checks regardless of frame cadence.
        final boolean sweep=research || (paired && now-entered<WARMUP_NS+MEASURE_NS-300_000_000L);
        final float yaw = kind == 5 ? (float)(5.0 * Math.sin(phase)) : sweep && kind==9 ? (float)(2.0*Math.sin(phase)) : 0f;
        if (kind == 5) x += 0.15 * Math.sin(phase);
        mc.player.getAbilities().flying = true;
        mc.player.setPos(x, y, z);
        mc.player.xo = x;
        mc.player.yo = y;
        mc.player.zo = z;
        mc.player.setYRot(yaw);
        mc.player.setXRot(0);
        mc.player.yRotO = yaw;
        mc.player.xRotO = 0;
        mc.player.yBodyRot = yaw;
        mc.player.yHeadRot = yaw;

        long passes = MirrorRenderer.completedPasses;
        long warm=research?4_000_000_000L:WARMUP_NS;
        if (lastFrame != 0 && now - entered >= warm && !finished) {
            if(trackReuse && reuseStart==null)reuseStart=counters();
            durations.add(now - lastFrame);
            reflectionPasses.add(passes - lastPasses);
        }
        lastFrame = now;
        lastPasses = passes;
        if (now - entered < warm + (research?8_000_000_000L:MEASURE_NS) || finished) return;
        finished = true;
        Path evidence = home.resolve("fps-evidence");
        Files.createDirectories(evidence);
        int error = glGetError();
        boolean shader = ShaderProbe.active();
        int iconified = GLFW.glfwGetWindowAttrib(mc.getWindow().getWindow(), GLFW.GLFW_ICONIFIED);
        String renderer = glGetString(GL_RENDERER);
        String vendor = glGetString(GL_VENDOR);
        int width = mc.getMainRenderTarget().width;
        int height = mc.getMainRenderTarget().height;
        if (durations.size() < 30) throw new IllegalStateException("Too few real frames: " + durations.size());
        if (shader == Boolean.getBoolean("simplymirrors.fpsWithoutShaders"))
            throw new IllegalStateException("Unexpected shader status for performance fixture");
        if (iconified != GLFW.GLFW_FALSE) throw new IllegalStateException("Benchmark window was minimized");
        if (error != GL_NO_ERROR) throw new IllegalStateException("OpenGL error: " + error);
        long totalPasses = 0;
        final long expectedPassesPerFrame = kind == 7 ? 0L : (kind == 4 ? 4L : 1L);
        for (int i = 0; i < reflectionPasses.size(); i++) {
            long count = reflectionPasses.get(i);
            if (count != expectedPassesPerFrame)
                throw new IllegalStateException("Scene " + scene + " frame " + i +
                        " rendered " + count + " reflection passes; expected " +
                        expectedPassesPerFrame);
            totalPasses += count;
        }

        List<Long> sorted = new ArrayList<Long>(durations);
        Collections.sort(sorted);
        long sum = 0;
        for (Long d : durations) sum += d;
        double measuredSeconds = sum / 1e9;
        double averageFps = durations.size() / measuredSeconds;
        double p50Ms = sorted.get(sorted.size() / 2) / 1e6;
        double p95Ms = sorted.get((int)Math.ceil(.95 * sorted.size()) - 1) / 1e6;
        double p99Ms = sorted.get((int)Math.ceil(.99 * sorted.size()) - 1) / 1e6;
        long heapUsed = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        var mirrorCode = MirrorRenderer.class.getProtectionDomain().getCodeSource();
        String rendererSource = mirrorCode == null ? "" : mirrorCode.getLocation().toExternalForm();
        StringBuilder json = new StringBuilder(12000);
        json.append("{\n\"scenario\":").append(scene)
            .append(",\n\"shaderActive\":").append(shader)
            .append(",\n\"glRenderer\":\"").append(renderer.replace("\\", "\\\\").replace("\"", "\\\"")).append("\"")
            .append(",\n\"glVendor\":\"").append(vendor.replace("\\", "\\\\").replace("\"", "\\\"")).append("\"")
            .append(",\n\"resolution\":\"").append(width).append("x").append(height).append("\"")
            .append(",\n\"windowIconified\":").append(iconified != GLFW.GLFW_FALSE)
            .append(",\n\"glError\":").append(error)
            .append(",\n\"rendererSource\":\"").append(rendererSource.replace("\\", "\\\\").replace("\"", "\\\"")).append("\"")
            .append(",\n\"heapUsedBytes\":").append(heapUsed)
            .append(",\n\"scissorCoverageCounters\":").append(coverageDelta(coverageCounters()))
            .append(",\n\"samples\":").append(durations.size())
            .append(",\n\"reflectionPasses\":").append(totalPasses)
            .append(",\n\"averageFps\":").append(String.format(Locale.ROOT, "%.3f", averageFps))
            .append(",\n\"p50FrameMs\":").append(String.format(Locale.ROOT, "%.3f", p50Ms))
            .append(",\n\"p95FrameMs\":").append(String.format(Locale.ROOT, "%.3f", p95Ms))
            .append(",\n\"p99FrameMs\":").append(String.format(Locale.ROOT, "%.3f", p99Ms))
            .append(",\n\"frameIntervalsNs\":[");
        for (int i = 0; i < durations.size(); i++) {
            if (i != 0) json.append(',');
            json.append(durations.get(i));
        }
        if(trackReuse) {
            long[] end=counters();
            json.append("],\n\"staticHits\":").append(end[0]-reuseStart[0])
                    .append(",\n\"turnHits\":").append(end[1]-reuseStart[1])
                    .append(",\n\"hybridFrames\":").append(end[2]-reuseStart[2])
                    .append(",\n\"passesPerFrame\":[");
        } else json.append("],\n\"passesPerFrame\":[");
        for (int i = 0; i < reflectionPasses.size(); i++) {
            if (i != 0) json.append(',');
            json.append(reflectionPasses.get(i));
        }
        json.append("]\n}\n");
        VisualCapture.save(mc.getMainRenderTarget().getColorTextureId(), width, height,
                evidence.resolve("scene-" + scene + ".png"));
        // The orchestrator parses the result as soon as it sees the file.
        Path result = evidence.resolve("scene-" + scene + ".json");
        Path pending = evidence.resolve("scene-" + scene + ".json.pending");
        Files.write(pending, json.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(pending, result, StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING);
        System.out.println("SIMPLY_MIRRORS_FPS_RESULT scenario=" + scene
                + " samples=" + durations.size() + " fps=" + averageFps
                + " p95ms=" + p95Ms + " passes=" + totalPasses);
    }
}
