package kerneln64.corruptor;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import kerneln64.corruptor.TimeCorruption.AsmDomain;
import kerneln64.corruptor.TimeCorruption.AsmMode;
import kerneln64.corruptor.TimeCorruption.Effect;
import kerneln64.corruptor.TimeCorruption.SoundMode;

/** Stockpile entries keep their own copy of the baseline and the chosen recipe. */
public final class TimeCorruptorStockpile {
    private static final int LEGACY_MAGIC = 0x4b544331; // KTC1
    private static final int MAGIC = 0x4b544332; // KTC2
    private static final int VMD_MAGIC = 0x4b544333; // KTC3
    private static final int MAX_STATE_BYTES = 128 * 1024 * 1024;
    public static final Path DIRECTORY = Path.of("Save", "TimeCorruptor");

    public record Entry(TimeCorruption recipe, byte[] baseline) {}

    private TimeCorruptorStockpile() {}

    public static byte[] readBaseline(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            byte[] bytes = in.readNBytes(MAX_STATE_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_STATE_BYTES)
                throw new IOException("Invalid baseline size.");
            return bytes;
        }
    }

    public static Path keep(Entry entry) throws IOException {
        Files.createDirectories(DIRECTORY);
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss"));
        Path destination = DIRECTORY.resolve(stamp + "-seed-" + entry.recipe().seed() + "-" + UUID.randomUUID() + ".ktc");
        Path temp = Files.createTempFile(DIRECTORY, "entry-", ".tmp");
        try {
            try (var out = new DataOutputStream(Files.newOutputStream(temp))) {
                TimeCorruption recipe = entry.recipe();
                boolean hasDomain = recipe.version() >= TimeCorruption.VMD_VERSION;
                out.writeInt(hasDomain ? VMD_MAGIC : MAGIC);
                out.writeByte(recipe.version());
                if (hasDomain) out.writeUTF(recipe.asmDomain().name());
                if (recipe.version() >= TimeCorruption.ASM_MODE_VERSION) out.writeUTF(recipe.asmMode().name());
                if (recipe.version() >= TimeCorruption.SOUND_SEQUENCER_VERSION)
                    out.writeUTF(recipe.soundMode().storedName(recipe.version()));
                out.writeUTF(recipe.romHash());
                out.writeInt(recipe.seed());
                out.writeByte(recipe.intensity());
                out.writeByte(recipe.effects().size());
                for (Effect effect : recipe.effects()) out.writeUTF(effect.name());
                if (entry.baseline().length == 0 || entry.baseline().length > MAX_STATE_BYTES)
                    throw new IOException("Invalid baseline size.");
                out.writeInt(entry.baseline().length);
                out.write(entry.baseline());
            }
            return Files.move(temp, destination);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    public static List<Path> entries() throws IOException {
        if (!Files.isDirectory(DIRECTORY)) return List.of();
        try (var files = Files.list(DIRECTORY)) {
            return files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".ktc"))
                    .sorted(Comparator.reverseOrder()).toList();
        }
    }

    public static Entry open(Path file) throws IOException {
        try (var in = new DataInputStream(Files.newInputStream(file))) {
            TimeCorruption recipe = readRecipe(in);
            int length = in.readInt();
            if (length <= 0 || length > MAX_STATE_BYTES) throw new IOException("Invalid baseline size.");
            byte[] baseline = in.readNBytes(length);
            if (baseline.length != length || in.read() != -1) throw new IOException("Invalid stockpile entry data.");
            return new Entry(recipe, baseline);
        }
    }

    public static TimeCorruption recipe(Path file) throws IOException {
        try (var in = new DataInputStream(Files.newInputStream(file))) {
            return readRecipe(in);
        }
    }

    private static TimeCorruption readRecipe(DataInputStream in) throws IOException {
        try {
            int magic = in.readInt();
            int version = switch (magic) {
                case LEGACY_MAGIC -> 1;
                case MAGIC, VMD_MAGIC -> in.readUnsignedByte();
                default -> throw new IOException("Unsupported stockpile entry format.");
            };
            if ((magic == VMD_MAGIC) != (version >= TimeCorruption.VMD_VERSION))
                throw new IOException("Invalid stockpile recipe version.");
            AsmDomain domain = magic == VMD_MAGIC ? AsmDomain.valueOf(in.readUTF()) : AsmDomain.ALL;
            AsmMode mode = version >= TimeCorruption.ASM_MODE_VERSION ? AsmMode.valueOf(in.readUTF()) : AsmMode.RANDOM;
            SoundMode sound = version >= TimeCorruption.SOUND_SEQUENCER_VERSION
                    ? SoundMode.readName(in.readUTF(), version) : SoundMode.NOTE_SCRAMBLE;
            String romHash = in.readUTF();
            int seed = in.readInt();
            int intensity = in.readUnsignedByte();
            int count = in.readUnsignedByte();
            if (count == 0 || count > Effect.values().length) throw new IOException("Invalid effect count.");
            EnumSet<Effect> effects = EnumSet.noneOf(Effect.class);
            for (int i = 0; i < count; i++) {
                if (!effects.add(Effect.valueOf(in.readUTF()))) throw new IOException("Repeated stockpile effect.");
            }
            return new TimeCorruption(romHash, seed, intensity, effects, version, domain, mode, sound);
        } catch (IllegalArgumentException error) {
            throw new IOException("Invalid stockpile recipe.", error);
        }
    }
}
