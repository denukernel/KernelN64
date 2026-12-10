package kerneln64.scripting;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;

/** Names and US one-shot sample IDs from the shared SM64 sound catalog. */
public final class Sm64SoundCatalog {
    private static final int BANK_AND_ID = 0xf0ff0000;
    private static final int SAMPLE_ID = 0x00ff0000;
    private static final int[] US_BANK_LIMITS = {0x70, 0x30, 0x40, 0x80, 0x20, 0x80, 0x20, 0x40, 0x80, 0x80};
    private static final Names NAMES = load();

    private record Names(Map<Integer, String> exact, Map<Integer, String> byId, List<int[]> oneShots) {}

    private Sm64SoundCatalog() {}

    static String name(int packed) {
        String exact = NAMES.exact().get(packed & ~0xf);
        return exact == null ? NAMES.byId().get(packed & BANK_AND_ID) : exact;
    }

    /** Keep the request's bank, flags, priority, and waiting status. The catalog omits status. */
    public static int replaceOneShot(int packed, int choice) {
        int bank = packed >>> 28;
        if ((packed & 0x8f) != 0x81) return packed;
        int original = (packed & SAMPLE_ID) >>> 16;
        return (packed & ~SAMPLE_ID) | (alternateOneShotId(bank, original, choice) << 16);
    }

    /** Pick a named one-shot dispatch entry from the same US sound bank. */
    public static int alternateOneShotId(int bank, int original, int choice) {
        if (bank < 0 || bank >= US_BANK_LIMITS.length || original < 0 || original >= US_BANK_LIMITS[bank]) return original;
        int[] samples = NAMES.oneShots().get(bank);
        if (samples.length < 2) return original;
        int index = Integer.remainderUnsigned(choice, samples.length);
        if (samples[index] == original) index = (index + 1) % samples.length;
        return samples[index];
    }

    private static Names load() {
        var exact = new HashMap<Integer, String>();
        var families = new HashMap<Integer, TreeSet<String>>();
        var samples = new java.util.ArrayList<TreeSet<Integer>>();
        for (int limit : US_BANK_LIMITS) samples.add(new TreeSet<>());
        try (var source = Sm64SoundCatalog.class.getResourceAsStream("sm64-sounds.properties")) {
            if (source != null) {
                var properties = new Properties();
                properties.load(source);
                for (String key : properties.stringPropertyNames()) {
                    int value = Integer.parseUnsignedInt(key, 16);
                    String names = properties.getProperty(key);
                    exact.put(value, names.replace("; ", " / "));
                    var aliases = families.computeIfAbsent(value & BANK_AND_ID, unused -> new TreeSet<>());
                    aliases.addAll(List.of(names.split("; ")));
                    int bank = value >>> 28;
                    int sample = (value & SAMPLE_ID) >>> 16;
                    if (bank < US_BANK_LIMITS.length && sample < US_BANK_LIMITS[bank] && (value & 0x80) != 0
                            && aliases.stream().anyMatch(Sm64SoundCatalog::namedSample)) {
                        samples.get(bank).add(sample);
                    }
                }
            }
        } catch (IOException | IllegalArgumentException error) {
            System.err.println("Could not load SM64 sound names: " + error.getMessage());
        }
        var byId = new HashMap<Integer, String>();
        families.forEach((key, names) -> {
            byId.put(key, String.join(" / ", names));
            int bank = key >>> 28;
            // Keep Peach sounds valid as input. Exclude the whole ID from the replacement pool,
            // even if another spelling or set of flags shares the ID.
            if (bank < samples.size() && names.stream().anyMatch(name -> name.contains("_PEACH_")))
                samples.get(bank).remove((key & SAMPLE_ID) >>> 16);
        });
        return new Names(Map.copyOf(exact), Map.copyOf(byId),
                samples.stream().map(group -> group.stream().mapToInt(Integer::intValue).toArray()).toList());
    }

    private static boolean namedSample(String name) {
        return !name.contains("_UNK") && !name.contains("_UNUSED") && !name.contains("_REGION");
    }
}
