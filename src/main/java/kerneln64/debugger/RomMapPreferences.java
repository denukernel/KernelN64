package kerneln64.debugger;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Objects;
import kerneln64.Main;

/** The approved file and its fingerprint are local settings for one ROM hash. */
public final class RomMapPreferences {
    private static final String PREFIX = "debugger.romMap.";
    private static final String LAST_DIRECTORY = PREFIX + "lastDirectory";
    private record Binding(String path, String fingerprint) {}
    private record LoadFailure(String hash, String message) {}
    private static volatile LoadFailure failure;

    private RomMapPreferences() {}

    private static Binding binding(String hash) {
        synchronized (Main.config) {
            return new Binding(Main.config.getProperty(PREFIX + hash + ".path"),
                Main.config.getProperty(PREFIX + hash + ".fingerprint"));
        }
    }

    static String savedPath(String hash) { return hash == null ? null : binding(hash).path; }
    static String lastDirectory() { return Main.config.getProperty(LAST_DIRECTORY); }

    static String status(String hash) {
        if (hash == null) return "Open a ROM to select its map.";
        KernelRomMap map = KernelRomMap.current(hash);
        if (map != null) return map.name + (map.verified ? " • ROM SHA-256 matched" : " • build confirmed manually");
        LoadFailure unavailable = failure;
        if (unavailable != null && hash.equals(unavailable.hash)) return unavailable.message;
        return "No map for the active ROM.";
    }

    /** Called by ROM loading before guest execution starts. */
    public static void restore(String hash) {
        Binding saved = binding(hash);
        KernelRomMap map = null;
        String problem = null;
        if (saved.path != null) {
            try {
                map = KernelRomMap.read(Path.of(saved.path), hash);
                if (!map.fingerprint.equals(saved.fingerprint)) throw new IOException("The saved map has changed. Select it again to confirm the build.");
            } catch (IOException | RuntimeException error) {
                map = null;
                problem = "Saved ROM map unavailable: " + error.getMessage();
            }
        }
        synchronized (Main.config) {
            if (!Objects.equals(hash, Main.currentRomHash) || !saved.equals(binding(hash))) return;
            KernelRomMap.attach(map);
            failure = problem == null ? null : new LoadFailure(hash, problem);
        }
    }

    static void save(String hash, Path path, KernelRomMap map) {
        synchronized (Main.config) {
            if (hash == null || !hash.equals(Main.currentRomHash)) throw new IllegalStateException("The active ROM changed.");
            if (map != null) {
                if (!hash.equals(map.romHash)) throw new IllegalArgumentException("The map belongs to another ROM.");
                Main.config.setProperty(PREFIX + hash + ".path", path.toString());
                Main.config.setProperty(PREFIX + hash + ".fingerprint", map.fingerprint);
                Main.config.setProperty(LAST_DIRECTORY, path.getParent().toString());
            } else {
                Main.config.remove(PREFIX + hash + ".path");
                Main.config.remove(PREFIX + hash + ".fingerprint");
            }
            KernelRomMap.attach(map);
            failure = null;
        }
    }
}
