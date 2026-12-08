package kerneln64.corruptor;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import kerneln64.Main;
import kerneln64.cpu.Cpu;

/** Reversible data-only corruption for the fingerprinted 24 MiB US extension. */
public final class Sm64DataCorruption {
    public enum Graphics {
        OFF, RAINBOW_WORLD, FACELESS_MARIO, UV_RANDOMIZER, VERTEX_JITTER, TRIANGLE_SHUFFLE, SEVERITY_2;
        @Override public String toString() { return this == SEVERITY_2 ? "faceless mario (severity 2)" : name().toLowerCase(Locale.ROOT).replace('_', ' '); }
    }
    public record Settings(Graphics graphics, Sm64M64Corruption.Mode music, Set<Integer> sequences, int seed, int intensity) {
        public Settings {
            Objects.requireNonNull(graphics); Objects.requireNonNull(music);
            sequences = Set.copyOf(sequences);
            if (intensity < 1 || intensity > 100 || sequences.stream().anyMatch(id -> id < 1 || id > 34))
                throw new IllegalArgumentException("Invalid corruption settings.");
        }
    }
    private record Asset(int slot, int id, int romStart, byte[] original, byte[] changed) {}
    private record Applied(int address, Asset asset) {}
    private static volatile Sm64DataCorruption live;
    private final List<Asset> assets = new ArrayList<>();
    private final Map<Integer, Applied> applied = new HashMap<>();
    private final Map<Integer, int[]> terrainAnchors = new HashMap<>();
    private Cpu owner;
    private int lastFrame = -1;
    private volatile long writtenBytes;
    private volatile int loadedAssets;
    private final boolean faceless, severityTwo;
    private boolean renderOnly;
    private record Terrain(int start, int end, int level) {}
    private volatile Terrain terrain;
    private static final int TABLE = 0x7b0860;

    public static boolean supported(ByteBuffer rom) {
        return rom != null && rom.limit() == 0x1800000 && TimeCorruption.supportsSm64(Main.currentRomHash);
    }

    public Sm64DataCorruption(byte[] rom, Settings settings) throws IOException {
        if (rom.length != 0x1800000 || !TimeCorruption.SM64_US_EXTENDED.equals(kerneln64.state.SaveStates.romHash(ByteBuffer.wrap(rom))))
            throw new IOException("ROM mode requires the supported original 24 MiB extended SM64 US ROM.");
        ByteBuffer image = ByteBuffer.wrap(rom);
        severityTwo = settings.graphics == Graphics.SEVERITY_2;
        faceless = settings.graphics == Graphics.FACELESS_MARIO || severityTwo;
        if (settings.graphics != Graphics.OFF) graphics(image, settings);
        if (faceless) Sm64SeverityTwo.editPeach(rom, this::addActor);
        if (severityTwo) Sm64SeverityTwo.editActors(rom, this::addActor);
        if (settings.music != Sm64M64Corruption.Mode.OFF) {
            int count = Short.toUnsignedInt(image.getShort(TABLE + 2));
            if (count != 35) throw new IOException("Unexpected sequence table.");
            for (int id : new TreeSet<>(settings.sequences)) {
                int entry = TABLE + 4 + id * 8;
                int start = TABLE + image.getInt(entry), size = image.getInt(entry + 4);
                if (size <= 0 || size > 65535 || start < TABLE || start > rom.length - size) continue;
                byte[] original = Arrays.copyOfRange(rom, start, start + size);
                byte[] changed = Sm64M64Corruption.edit(original, settings.music, settings.seed ^ id * 0x45d9f3b, settings.intensity);
                add(new Asset(-1, id, start, original, changed));
            }
        }
        if (assets.isEmpty()) throw new IOException("No supported data changed. Try another mode, sequence selection, intensity or seed.");
    }

    public int changedBytes() {
        int count = 0;
        for (Asset asset : assets) for (int i = 0; i < asset.original.length; i++)
            if (asset.original[i] != asset.changed[i]) count++;
        return count;
    }
    public String liveReport() {
        return writtenBytes == 0 ? "rdram: waiting for a matching selected level or music sequence to load."
                : "rdram: " + writtenBytes + " bytes written across " + loadedAssets + " asset loads; live updates active.";
    }
    public byte[] romImage(byte[] original) {
        byte[] result = original.clone();
        for (Asset asset : assets) System.arraycopy(asset.changed, 0, result, asset.romStart, asset.changed.length);
        return result;
    }
    private void add(Asset asset) { if (!Arrays.equals(asset.original, asset.changed)) assets.add(asset); }
    private void addActor(int slot, int start, byte[] original, byte[] changed) {
        add(new Asset(slot, 0, start, original, changed));
    }

    private void graphics(ByteBuffer image, Settings settings) throws IOException {
        record Segment(int level, int slot, int start, int end) {}
        var segments = new ArrayList<Segment>();
        var lists = new HashMap<Integer, List<int[]>>();
        try (var stream = Sm64DataCorruption.class.getResourceAsStream("/resources/sm64-corruption-layout.properties")) {
            if (stream == null) throw new IOException("Missing graphics layout.");
            try (var reader = new BufferedReader(new InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null;) {
                    if (line.startsWith("#") || line.isBlank()) continue;
                    String[] fields = line.split(" ");
                    int level = Integer.parseInt(fields[1]);
                    if (fields[0].equals("segment")) segments.add(new Segment(level, Integer.parseInt(fields[2]), Integer.parseInt(fields[3], 16), Integer.parseInt(fields[4], 16)));
                    else lists.computeIfAbsent(level, key -> new ArrayList<>()).add(new int[] {Integer.parseInt(fields[2], 16), Integer.parseInt(fields[3], 16)});
                }
            }
        }
        // Raw segment-4 load at ROM 0x2ABCA0, verified against the supported image.
        segments.add(new Segment(0, 4, 0x823b70, 0x858ee8));
        for (Segment segment : segments) {
            byte[] original = Arrays.copyOfRange(image.array(), segment.start, segment.end);
            byte[] changed = original.clone();
            ByteBuffer data = ByteBuffer.wrap(changed);
            if (faceless && segment.slot == 4) {
                // Replace the overalls button material with solid blue and retain every draw.
                for (int p = 0x1090; p < 0x1890; p += 2) data.putShort(p, (short) 0x003f);
            }
            var random = new Random(settings.seed ^ segment.start);
            var visitedVertices = new HashSet<Integer>();
            List<int[]> ranges = lists.getOrDefault(segment.level, List.of());
            List<Integer> anchors = new ArrayList<>();
            for (int[] range : ranges) {
                boolean[] cache = new boolean[16];
                for (int p = range[0] - segment.start; p + 8 <= range[1] - segment.start; p += 8) {
                    int w0 = data.getInt(p), w1 = data.getInt(p + 4), op = w0 >>> 24;
                    if (op == 6) Arrays.fill(cache, false); // A called list can replace inherited cache entries.
                    if (w0 == 0xbf000000) {
                        if (settings.graphics == Graphics.TRIANGLE_SHUFFLE) {
                            int a = (w1 >>> 16) & 255, b = (w1 >>> 8) & 255, c = w1 & 255;
                            if ((w1 >>> 24) != 0 || a % 10 != 0 || b % 10 != 0 || c % 10 != 0
                                    || a >= 160 || b >= 160 || c >= 160 || !cache[a / 10] || !cache[b / 10] || !cache[c / 10]) continue;
                            var available = new ArrayList<Integer>();
                            for (int index = 0; index < 16; index++) if (cache[index]) available.add(index);
                            if (available.size() >= 3 && random.nextInt(100) < settings.intensity) {
                                Collections.shuffle(available, random);
                                data.putInt(p + 4, (available.get(0) * 10 << 16) | (available.get(1) * 10 << 8) | available.get(2) * 10);
                            }
                        }
                    }
                    if (settings.graphics == Graphics.RAINBOW_WORLD && (w0 == 0xb7000000 || w0 == 0xb6000000)
                            && (w1 & ~0x00ffffff) == 0)
                        data.putInt(p + 4, op == 0xb7 ? w1 & ~0x20000 : w1 | 0x20000);
                    if (op != 4 || (w1 >>> 24) != segment.slot) continue;
                    int count = ((w0 >>> 20) & 15) + 1, first = (w0 >>> 16) & 15;
                    int vertex = w1 & 0xffffff;
                    if ((w0 & 0xffff) != count * 16 || first + count > 16 || (vertex & 7) != 0
                            || vertex > data.limit() - count * 16) continue;
                    Arrays.fill(cache, first, first + count, true);
                    if (faceless && segment.slot == 7 && anchors.size() < 12
                            && (anchors.isEmpty() || p - anchors.getLast() >= 64)) anchors.add(p);
                    for (int i = 0; i < count; i++) {
                        int at = vertex + i * 16;
                        if (!visitedVertices.add(at) || !faceless && random.nextInt(100) >= settings.intensity) continue;
                        if (settings.graphics == Graphics.RAINBOW_WORLD) {
                            float hue = (data.getShort(at) + data.getShort(at + 2) + data.getShort(at + 4)) / 3000f;
                            int rgb = java.awt.Color.HSBtoRGB(hue - (float) Math.floor(hue), 1, 1);
                            data.putInt(at + 12, (rgb << 8) | 255);
                        }
                        if (faceless) { data.putShort(at + 8, (short) 0); data.putShort(at + 10, (short) 0); }
                        if (settings.graphics == Graphics.UV_RANDOMIZER) { data.putShort(at + 8, (short) random.nextInt(4096)); data.putShort(at + 10, (short) random.nextInt(4096)); }
                        if (settings.graphics == Graphics.VERTEX_JITTER) for (int axis = 0; axis < 3; axis++)
                            data.putShort(at + axis * 2, (short) Math.clamp(data.getShort(at + axis * 2) + random.nextInt(81) - 40, -32768, 32767));
                    }
                }
            }
            if (anchors.size() >= 3) terrainAnchors.put(segment.level, anchors.stream().mapToInt(Integer::intValue).toArray());
            add(new Asset(segment.slot, segment.level, segment.start, original, changed));
        }
    }

    public void start(Cpu cpu) {
        stop(cpu); owner = cpu; live = this; update(cpu);
    }
    public void startRomRendering(Cpu cpu) {
        if (!faceless) return;
        owner = cpu; renderOnly = true; live = this; update(cpu);
    }
    /** Scope the view-dependent mapping to owned terrain batches, leaving HUD and Mario state alone. */
    public static boolean facelessTerrain(ByteBuffer ram, int address, int count) {
        Terrain current = terrainFor(ram);
        return current != null && count > 0 && address >= current.start && (long) address + count * 16L <= current.end;
    }
    private static Terrain terrainFor(ByteBuffer ram) {
        Sm64DataCorruption current = active(ram);
        Terrain area = current == null ? null : current.terrain;
        return area != null && ram.getInt(0x33b41c) == area.start
                && Short.toUnsignedInt(ram.getShort(0x32ddf8)) == area.level ? area : null;
    }
    private static Sm64DataCorruption active(ByteBuffer ram) {
        Sm64DataCorruption current = live;
        return current != null && current.faceless && current.owner == Main.cpu && Main.mem != null
                && ram == Main.mem.RDRAM ? current : null;
    }
    public static boolean facelessRendering(ByteBuffer ram) { return active(ram) != null; }
    public static boolean crystalRendering(ByteBuffer ram, int address) {
        Sm64DataCorruption current = active(ram);
        return current != null && current.severityTwo && Sm64SeverityTwo.crystalBatch(ram, address);
    }
    private static boolean waterTexture(ByteBuffer ram, int texture) {
        int base = ram.getInt(0x33b408);
        if (base < 0x1000) return false;
        return switch (texture - base) {
            case 0x11c58, 0x12458, 0x12c58 -> true;
            default -> false;
        };
    }
    public static int sparklePhase(ByteBuffer ram, int texture) {
        Sm64DataCorruption current = active(ram);
        return current != null && current.severityTwo && waterTexture(ram, texture)
                ? (ram.getInt(0x32d5d4) >>> 2) & 7 : -1;
    }
    public static void sparkleRow(byte[] tmem, int offset, int row, int phase) {
        Sm64SeverityTwo.sparkleRow(tmem, offset, row, phase);
    }
    public static void shadeVertex(ByteBuffer ram, int batch, int texture, float[] uv, float[] color) {
        Sm64DataCorruption current = active(ram);
        if (current == null) return;
        int tick = ram.getInt(0x32d5d4);
        if (current.severityTwo && Sm64SeverityTwo.crystalBatch(ram, batch)) {
            Sm64SeverityTwo.shadeCrystal(tick, uv, color);
        } else if (current.severityTwo && Sm64SeverityTwo.treeBatch(ram, batch)) {
            color[0] = color[1] = color[2] = 1f;
        } else if (!current.severityTwo && waterTexture(ram, texture)) {
            Sm64SeverityTwo.scrollWater(tick, terrainOffset(ram, true), terrainOffset(ram, false), uv);
        }
        if (current.severityTwo) Sm64SeverityTwo.distortActor(ram, batch, tick, uv);
    }
    public static float terrainOffset(ByteBuffer ram, boolean horizontal) {
        // MarioState.pos: movement changes the mapping even when camera yaw stays fixed.
        float value = ram.getFloat(horizontal ? 0x33b1ac : 0x33b1b4);
        return Float.isFinite(value) ? (value % 4096f) / 64f : 0;
    }
    public static void reset() { live = null; }
    public static void stop(Cpu cpu) {
        Sm64DataCorruption current = live;
        live = null;
        if (current == null || current.owner != cpu || cpu != Main.cpu) return;
        ByteBuffer ram = Main.mem.RDRAM;
        for (Applied write : current.applied.values()) {
            // Whole-allocation guard prevents undoing a newly loaded asset at a recycled address.
            if (current.matchesTerrain(ram, write.address, write.asset)) current.swapTerrain(ram, write.address, write.asset, true);
            else if (matches(ram, write.address, write.asset.changed)) put(ram, write.address, write.asset.original);
        }
        current.applied.clear();
    }
    public static void onInstruction(Cpu cpu, int pc, int instruction) {
        Sm64DataCorruption current = live;
        if (current != null && cpu == current.owner && pc == 0x8027e130 && instruction == 0x27bdffc8
                && Main.video.currentFrame != current.lastFrame) {
            current.lastFrame = Main.video.currentFrame;
            current.update(cpu);
        }
    }
    private void update(Cpu cpu) {
        if (cpu != Main.cpu || !renderOnly && !supported(Main.mem.rom)) return;
        ByteBuffer ram = Main.mem.RDRAM;
        Terrain nextTerrain = null;
        for (Asset asset : assets) {
            if (asset.slot >= 0) {
                if (asset.slot == 7 && Short.toUnsignedInt(ram.getShort(0x32ddf8)) != asset.id) continue;
                int address = ram.getInt(0x33b400 + asset.slot * 4);
                if (matchesTerrain(ram, address, asset)) {
                    nextTerrain = new Terrain(address, address + asset.changed.length, asset.id);
                    if (!renderOnly && (applied.get(address) == null || applied.get(address).asset != asset
                            || !nextTerrain.equals(terrain))) {
                        int count = swapTerrain(ram, address, asset, false);
                        applied.put(address, new Applied(address, asset));
                        if (count > 0) { writtenBytes += count; loadedAssets++; }
                    }
                } else if (!renderOnly && !(faceless && asset.slot == 7)) {
                    apply(ram, address, asset);
                }
            } else if (!renderOnly) for (int player = 0; player < 2; player++) {
                int base = 0x222618 + player * 0x140;
                if ((ram.get(base) & 0x98) != 0x80 || (ram.get(base + 5) & 255) != asset.id) continue;
                int pointer = ram.getInt(base + 0x14);
                if ((pointer >>> 24) == 0x80) apply(ram, pointer & 0xffffff, asset);
            }
        }
        terrain = nextTerrain;
    }
    private boolean matchesTerrain(ByteBuffer ram, int address, Asset asset) {
        if (!faceless || asset.slot != 7 || address < 0x1000 || address > ram.limit() - asset.original.length) return false;
        int[] anchors = terrainAnchors.get(asset.id);
        if (anchors == null) return false;
        ByteBuffer original = ByteBuffer.wrap(asset.original);
        for (int anchor : anchors) if (ram.getLong(address + anchor) != original.getLong(anchor)) return false;
        return true;
    }
    private int swapTerrain(ByteBuffer ram, int address, Asset asset, boolean undo) {
        byte[] from = undo ? asset.changed : asset.original;
        byte[] to = undo ? asset.original : asset.changed;
        int written = 0;
        // A Vtx texture coordinate is a halfword. Preserve any value owned by the game.
        for (int i = 0; i + 1 < from.length; i += 2) {
            if ((from[i] == to[i] && from[i + 1] == to[i + 1])
                    || ram.get(address + i) != from[i] || ram.get(address + i + 1) != from[i + 1]) continue;
            ram.put(address + i, to[i]);
            ram.put(address + i + 1, to[i + 1]);
            written += 2;
        }
        return written;
    }
    private void apply(ByteBuffer ram, int address, Asset asset) {
        if (address < 0x1000 || address > ram.limit() - asset.original.length) return;
        Applied old = applied.get(address);
        if (old != null && old.asset == asset && matches(ram, address, asset.changed)) return;
        if (!matches(ram, address, asset.original)) return;
        put(ram, address, asset.changed); applied.put(address, new Applied(address, asset));
        long count = 0;
        for (int i = 0; i < asset.original.length; i++) if (asset.original[i] != asset.changed[i]) count++;
        writtenBytes += count; loadedAssets++;
    }
    private static boolean matches(ByteBuffer ram, int address, byte[] bytes) {
        if (address < 0 || address > ram.limit() - bytes.length) return false;
        return ram.slice(address, bytes.length).equals(ByteBuffer.wrap(bytes));
    }
    private static void put(ByteBuffer ram, int address, byte[] bytes) { ram.slice(address, bytes.length).put(bytes); }
}
