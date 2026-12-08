package kerneln64.scripting;

import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import kerneln64.Main;
import kerneln64.cpu.Cpu;
import plugin.GfxPlugin;

/** Entry points for the emulator plugin paths. */
public final class LuaPluginHooks {
    record VideoOverrides(Boolean lighting, Boolean hallOfMirrors, Map<Integer, Integer> colors) {
        static final VideoOverrides NONE = new VideoOverrides(null, null, Map.of());
    }

    record RenderPass(Cpu cpu, VideoOverrides overrides, long textureVersion,
                      boolean commands, boolean vertices, boolean textures, boolean displayLists) {
        static final RenderPass NONE = new RenderPass(null, VideoOverrides.NONE, 0, false, false, false, false);
    }

    private static final AtomicLong textureVersion = new AtomicLong();
    // JOGL can run synchronous display work on a different thread while the CPU waits.
    private static volatile RenderPass rendering = RenderPass.NONE;

    private LuaPluginHooks() {}

    public static void processVideo(GfxPlugin plugin, int address, int length) {
        Cpu cpu = scriptCpu();
        if (cpu == null) {
            plugin.processDList();
            return;
        }
        LuaScripts.runPluginTask(cpu, true, address, length);
        VideoOverrides overrides = LuaScripts.videoOverrides(cpu);
        boolean commands = false, vertices = false, textures = false, displayLists = false;
        for (LuaScripts.Session session : LuaScripts.pluginSessions()) {
            if (!session.acceptsPluginTask(cpu)) continue;
            commands |= !session.videoCommands.isEmpty();
            vertices |= !session.onVertices.isnil();
            textures |= !session.onTexture.isnil();
            displayLists |= !session.displayListModes.isEmpty() || !session.onDisplayList.isnil();
        }
        rendering = new RenderPass(cpu, overrides, textures ? textureVersion.get() : 0,
                commands, vertices, textures, displayLists);
        try {
            plugin.processDList();
        } finally {
            rendering = RenderPass.NONE;
            LuaScripts.finishPluginCallbacks(cpu);
        }
    }

    public static void beforeAudioTask(int address, int length) {
        Cpu cpu = scriptCpu();
        if (cpu != null) LuaScripts.runPluginTask(cpu, false, address, length);
    }

    public static boolean vertexLighting(boolean guestLighting) {
        Boolean override = rendering.overrides().lighting();
        return override == null ? guestLighting : override;
    }

    public static boolean hallOfMirrors(boolean configured) {
        Boolean override = rendering.overrides().hallOfMirrors();
        return override == null ? configured : override;
    }

    public static int commandColor(int opcode, int word) {
        Map<Integer, Integer> colors = rendering.overrides().colors();
        if (colors.isEmpty()) return word;
        Integer rgb = colors.get(opcode);
        return rgb == null ? word : (rgb << 8) | (word & 0xff);
    }

    static RenderPass renderPass() { return rendering; }

    static void invalidateTextures() { textureVersion.incrementAndGet(); }

    static Cpu scriptCpu() {
        Cpu cpu = Main.cpu;
        return LuaScripts.running() && cpu != null && cpu.emuThread == Thread.currentThread() ? cpu : null;
    }
}
