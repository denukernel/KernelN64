package kerneln64.scripting;

import java.nio.ByteBuffer;
import java.util.function.IntFunction;
import aziaudio.hle.abi1.ABI1;
import javax.media.opengl.GL;
import kerneln64.cpu.Cpu;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;

/** Applies validated Lua changes to plugin-owned command operands and buffers. */
public final class LuaPluginTransforms {
    private static final int SET_TILE = 0xf5;
    private static final int TILE_SHIFT_MASK = 0x00003c0f;
    private static final int MIX = 0x0c;
    private static final int PCM_BYTES_PER_CHUNK = 256 * 4;
    private static final int MAX_TEXTURE_PIXELS = 65_536;
    private static final String[][] VERTEX_FIELDS = {
            {"x", "y", "z"}, {"nx", "ny", "nz"}, {"s", "t"}, {"r", "g", "b", "a"}
    };

    private LuaPluginTransforms() {}

    public enum DisplayListMode { NORMAL, HIDE, EXCLUDE }

    public static DisplayListMode displayListMode(int address, int depth, String kind) {
        var pass = LuaPluginHooks.renderPass();
        if (!pass.displayLists()) return DisplayListMode.NORMAL;

        DisplayListMode mode = DisplayListMode.NORMAL;
        for (var session : LuaScripts.pluginSessions()) {
            if (!session.acceptsPluginTask(pass.cpu())) continue;
            DisplayListMode setting = session.displayListModes.get(address);
            if (!session.onDisplayList.isnil()) {
                DisplayListMode[] result = {null};
                session.transform(() -> {
                    LuaValue value = session.onDisplayList.call(unsigned(address), LuaValue.valueOf(depth),
                            LuaValue.valueOf(kind));
                    DisplayListMode selected = LuaApi.displayListMode(value);
                    if (session.acceptTransformResult()) result[0] = selected;
                });
                if (session.stopRequested) continue;
                if (result[0] != null) setting = result[0];
            }
            if (setting != null) mode = setting;
        }
        return mode;
    }

    public static int videoCommand(int address, int opcode, int first, int second) {
        int overridden = LuaPluginHooks.commandColor(opcode, second);
        var pass = LuaPluginHooks.renderPass();
        if (!pass.commands()) return overridden;
        if (opcode == SET_TILE && ((second >>> 24) & 7) == 7) return overridden;
        if (opcode != SET_TILE && (opcode < 0xf8 || opcode > 0xfb)) return overridden;

        int[] word = {overridden};
        for (var session : LuaScripts.pluginSessions()) {
            if (!session.acceptsPluginTask(pass.cpu())) continue;
            LuaValue callback = session.videoCommands.get(opcode);
            if (callback == null) continue;
            session.transform(() -> {
                LuaValue result = callback.invoke(LuaValue.varargsOf(new LuaValue[]{
                        unsigned(word[0]), unsigned(address), unsigned(first)
                })).arg1();
                if (result.isnil()) return;
                int value = (int) checkedInteger(result, 0, 0xffffffffL);
                if (!session.acceptTransformResult()) return;
                word[0] = opcode == SET_TILE ? (word[0] & ~TILE_SHIFT_MASK) | (value & TILE_SHIFT_MASK) : value;
            });
        }
        return word[0];
    }

    public static boolean hasVertexHooks() {
        return LuaPluginHooks.renderPass().vertices();
    }

    public static void vertices(int address, int count, boolean lighting, IntFunction<float[][]> fetch) {
        var pass = LuaPluginHooks.renderPass();
        if (!pass.vertices() || count <= 0) return;
        float[][][] buffers = new float[count][][];
        for (int i = 0; i < count; i++) buffers[i] = fetch.apply(i);
        for (var session : LuaScripts.pluginSessions()) {
            if (!session.acceptsPluginTask(pass.cpu()) || session.onVertices.isnil()) continue;
            session.transform(() -> transformVertices(session, address, lighting, buffers));
        }
    }

    private static void transformVertices(LuaScripts.Session session, int address, boolean lighting, float[][][] buffers) {
        LuaTable vertices = new LuaTable(buffers.length, 0);
        for (int index = 0; index < buffers.length; index++) {
            LuaTable entry = new LuaTable(0, 12);
            for (int group = 0; group < VERTEX_FIELDS.length; group++) {
                for (int axis = 0; axis < VERTEX_FIELDS[group].length; axis++) {
                    if (vertexFieldAvailable(group, axis, lighting)) {
                        entry.rawset(VERTEX_FIELDS[group][axis], LuaValue.valueOf(buffers[index][group][axis]));
                    }
                }
            }
            vertices.rawset(index + 1, entry);
        }
        LuaValue result = session.onVertices.call(vertices, unsigned(address), LuaValue.valueOf(lighting));
        if (LuaValue.FALSE.equals(result)) return;

        float[][][] updated = new float[buffers.length][VERTEX_FIELDS.length][];
        for (int index = 0; index < buffers.length; index++) {
            LuaTable entry = vertices.rawget(index + 1).checktable();
            for (int group = 0; group < VERTEX_FIELDS.length; group++) {
                updated[index][group] = new float[VERTEX_FIELDS[group].length];
                for (int axis = 0; axis < updated[index][group].length; axis++) {
                    if (!vertexFieldAvailable(group, axis, lighting)) continue;
                    LuaValue field = entry.rawget(VERTEX_FIELDS[group][axis]);
                    updated[index][group][axis] = field.isnil() ? buffers[index][group][axis] : vertexValue(field, group);
                }
            }
        }
        if (!session.acceptTransformResult()) return;
        for (int index = 0; index < buffers.length; index++) {
            for (int group = 0; group < VERTEX_FIELDS.length; group++) {
                for (int axis = 0; axis < updated[index][group].length; axis++) {
                    if (vertexFieldAvailable(group, axis, lighting)) {
                        buffers[index][group][axis] = updated[index][group][axis];
                    }
                }
            }
        }
    }

    private static boolean vertexFieldAvailable(int group, int axis, boolean lighting) {
        if (group == 1) return lighting;
        return group != 3 || !lighting || axis == 3;
    }

    private static float vertexValue(LuaValue value, int group) {
        double number = value.checkdouble();
        double max = group == 3 ? 1 : group == 1 ? 255 : 1_000_000;
        if (!Double.isFinite(number) || number < (group == 3 ? 0 : -max) || number > max) {
            throw new LuaError("vertex value is outside the supported range");
        }
        return (float) number;
    }

    public static long textureVersion() {
        return LuaPluginHooks.renderPass().textureVersion();
    }

    public static void texture(ByteBuffer pixels, int type, int width, int height, int format, int size, int crc) {
        var pass = LuaPluginHooks.renderPass();
        int bytes = switch (type) {
            case GL.GL_UNSIGNED_BYTE -> 4;
            case GL.GL_UNSIGNED_SHORT_4_4_4_4, GL.GL_UNSIGNED_SHORT_5_5_5_1 -> 2;
            default -> 0;
        };
        long count = (long) width * height;
        if (!pass.textures() || bytes == 0 || width <= 0 || height <= 0
                || count > MAX_TEXTURE_PIXELS || count * bytes > pixels.limit()) return;

        for (var session : LuaScripts.pluginSessions()) {
            if (!session.acceptsPluginTask(pass.cpu()) || session.onTexture.isnil()) continue;
            session.transform(() -> {
                LuaTable colors = new LuaTable((int) count, 0);
                for (int i = 0; i < count; i++) colors.rawset(i + 1, unsigned(readPixel(pixels, i * bytes, type)));
                LuaValue result = session.onTexture.invoke(LuaValue.varargsOf(new LuaValue[]{
                        colors, LuaValue.valueOf(width), LuaValue.valueOf(height),
                        LuaValue.valueOf(format), LuaValue.valueOf(size), unsigned(crc)
                })).arg1();
                if (LuaValue.FALSE.equals(result)) return;
                int[] updated = new int[(int) count];
                for (int i = 0; i < count; i++) {
                    updated[i] = (int) checkedInteger(colors.rawget(i + 1), 0, 0xffffffffL);
                }
                if (!session.acceptTransformResult()) return;
                for (int i = 0; i < count; i++) writePixel(pixels, i * bytes, type, updated[i]);
            });
        }
    }

    private static int readPixel(ByteBuffer pixels, int offset, int type) {
        if (type == GL.GL_UNSIGNED_BYTE) {
            return ((pixels.get(offset) & 255) << 24) | ((pixels.get(offset + 1) & 255) << 16)
                    | ((pixels.get(offset + 2) & 255) << 8) | (pixels.get(offset + 3) & 255);
        }
        int raw = pixels.getShort(offset) & 0xffff;
        if (type == GL.GL_UNSIGNED_SHORT_5_5_5_1) {
            return (((raw >>> 11) & 31) * 255 / 31 << 24) | (((raw >>> 6) & 31) * 255 / 31 << 16)
                    | (((raw >>> 1) & 31) * 255 / 31 << 8) | ((raw & 1) * 255);
        }
        return ((raw >>> 12) * 17 << 24) | (((raw >>> 8) & 15) * 17 << 16)
                | (((raw >>> 4) & 15) * 17 << 8) | ((raw & 15) * 17);
    }

    private static void writePixel(ByteBuffer pixels, int offset, int type, int rgba) {
        if (type == GL.GL_UNSIGNED_BYTE) {
            pixels.put(offset, (byte) (rgba >>> 24));
            pixels.put(offset + 1, (byte) (rgba >>> 16));
            pixels.put(offset + 2, (byte) (rgba >>> 8));
            pixels.put(offset + 3, (byte) rgba);
        } else if (type == GL.GL_UNSIGNED_SHORT_5_5_5_1) {
            int packed = ((rgba >>> 27) << 11) | (((rgba >>> 19) & 31) << 6)
                    | (((rgba >>> 11) & 31) << 1) | ((rgba >>> 7) & 1);
            pixels.putShort(offset, (short) packed);
        } else {
            int packed = ((rgba >>> 28) << 12) | (((rgba >>> 20) & 15) << 8)
                    | (((rgba >>> 12) & 15) << 4) | ((rgba >>> 4) & 15);
            pixels.putShort(offset, (short) packed);
        }
    }

    public static long audioCommand(int abi, int address, int first, int second) {
        int opcode = first >>> 24;
        int shift = opcode == MIX || abi != 3 ? 0 : 14;
        Cpu cpu = opcode == MIX || opcode == 0x05 ? LuaPluginHooks.scriptCpu() : null;
        if (cpu == null) return packWords(first, second);
        int raw = shift == 0 ? first & 0xffff : (second >>> shift) & 0xffff;
        int pitchLimit = opcode == MIX ? 0 : pitchLimit(abi, second);
        int[] operand = {opcode == MIX ? (short) raw : raw};
        for (var session : LuaScripts.pluginSessions()) {
            if (!session.acceptsPluginTask(cpu)) continue;
            LuaValue callback = session.audioCommands.get(opcode);
            if (callback == null) continue;
            session.transform(() -> {
                LuaValue result = callback.call(LuaValue.valueOf(operand[0]), LuaValue.valueOf(abi), unsigned(address));
                if (result.isnil()) return;
                int next = opcode == MIX
                        ? (int) checkedInteger(result, -32768, 32767)
                        : (int) checkedInteger(result, 0, pitchLimit);
                if (session.acceptTransformResult()) operand[0] = next;
            });
        }
        int bits = operand[0] & 0xffff;
        return shift == 0 ? packWords((first & 0xffff0000) | bits, second)
                : packWords(first, (second & ~(0xffff << shift)) | (bits << shift));
    }

    public static boolean hasAudioCommands() {
        Cpu cpu = LuaPluginHooks.scriptCpu();
        if (cpu == null) return false;
        for (var session : LuaScripts.pluginSessions()) {
            if (session.acceptsPluginTask(cpu) && !session.audioCommands.isEmpty()) return true;
        }
        return false;
    }

    private static int pitchLimit(int abi, int second) {
        int source = abi == 3 ? (((second >>> 2) & 0xfff) + 0x4f0) / 2 - 4 : ABI1.AudioInBuffer / 2 - 4;
        int count = abi == 3 ? 0x170 / 2 : ((ABI1.AudioCount + 0xf) & 0xfff0) / 2;
        if (count == 0) return 65535;
        int lastAdvance = Math.max(0, ABI1.BufferSpaceShort.capacity() - source - 4);
        // Include the largest possible fractional phase entering the command.
        return (int) Math.min(65535, ((long) lastAdvance << 16) / (2L * count));
    }

    public static void samples(byte[] pcm, int sampleRate) {
        Cpu cpu = LuaPluginHooks.scriptCpu();
        if (cpu == null) return;
        var sessions = LuaScripts.pluginSessions().stream()
                .filter(session -> session.acceptsPluginTask(cpu) && !session.onSamples.isnil()).toList();
        if (sessions.isEmpty()) return;
        try {
            for (int start = 0; start + 3 < pcm.length; start += PCM_BYTES_PER_CHUNK) {
                int count = Math.min(PCM_BYTES_PER_CHUNK, pcm.length - start) / 2 & ~1;
                int offset = start;
                for (var session : sessions) {
                    if (!session.acceptsPluginTask(cpu) || session.onSamples.isnil()) continue;
                    session.transform(() -> transformSamples(session, pcm, sampleRate, offset, count));
                }
            }
        } finally {
            LuaScripts.finishPluginCallbacks(cpu);
        }
    }

    private static void transformSamples(LuaScripts.Session session, byte[] pcm, int rate, int offset, int count) {
        LuaTable samples = new LuaTable(count, 0);
        for (int i = 0; i < count; i++) {
            int index = offset + i * 2;
            samples.rawset(i + 1, LuaValue.valueOf((short) ((pcm[index] << 8) | (pcm[index + 1] & 255))));
        }
        LuaValue result = session.onSamples.call(samples, LuaValue.valueOf(rate), LuaValue.valueOf(count / 2));
        if (LuaValue.FALSE.equals(result)) return;
        short[] updated = new short[count];
        for (int i = 0; i < count; i++) updated[i] = (short) checkedInteger(samples.rawget(i + 1), -32768, 32767);
        if (!session.acceptTransformResult()) return;
        for (int i = 0; i < count; i++) {
            int index = offset + i * 2;
            pcm[index] = (byte) (updated[i] >>> 8);
            pcm[index + 1] = (byte) updated[i];
        }
    }

    public static void finishAudioCommands() {
        Cpu cpu = LuaPluginHooks.scriptCpu();
        if (cpu != null) LuaScripts.finishPluginCallbacks(cpu);
    }

    private static long checkedInteger(LuaValue value, long min, long max) {
        long number = LuaApi.integer(value);
        if (number < min || number > max) throw new LuaError("expected an integer from " + min + " to " + max);
        return number;
    }

    private static long packWords(int first, int second) {
        return ((long) first << 32) | Integer.toUnsignedLong(second);
    }

    private static LuaValue unsigned(int word) {
        return LuaValue.valueOf((double) Integer.toUnsignedLong(word));
    }
}
