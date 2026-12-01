package kerneln64.ui;
import kerneln64.Main;


import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/** Local, user-maintained records keyed by exact ROM SHA-256. */
public final class CompatibilityDatabase {
    private static final Path FILE = Path.of("Compatibility.properties");
    private static final Properties records = new Properties();
    static {
        if (Files.isRegularFile(FILE)) try (InputStream in = Files.newInputStream(FILE)) { records.load(in); }
        catch (IOException error) { System.err.println("Cannot read compatibility database: " + error); }
    }
    public static synchronized void recordRom(File rom, String hash) {
        records.setProperty(hash + ".name", rom.getName());
        records.setProperty(hash + ".lastOpened", Instant.now().toString());
        try { save(); } catch (IOException error) { System.err.println("Cannot save compatibility database: " + error); }
    }
    public static synchronized List<String> hashes() {
        return records.stringPropertyNames().stream().filter(key -> key.endsWith(".name")).map(key -> key.substring(0, key.length() - 5))
            .sorted(Comparator.comparing(hash -> get(hash, "name", ""), String.CASE_INSENSITIVE_ORDER)).toList();
    }
    public static synchronized String get(String hash, String key, String fallback) { return records.getProperty(hash + "." + key, fallback); }
    public static synchronized void update(String hash, String status, String notes, String graphics, String audio, String input) throws IOException {
        records.setProperty(hash + ".status", status); records.setProperty(hash + ".notes", notes);
        records.setProperty(hash + ".graphics", graphics); records.setProperty(hash + ".audio", audio); records.setProperty(hash + ".input", input);
        records.setProperty(hash + ".tested", Instant.now().toString()); save();
    }
    public record SceneResult(String scene, String renderer, String boot, String graphics,
                              String audio, String saveLoad, String notes, String tested) {}

    static synchronized List<SceneResult> scenes(String hash) {
        String prefix = hash + ".scene.";
        return records.stringPropertyNames().stream()
            .filter(key -> key.startsWith(prefix) && key.endsWith(".title"))
            .map(key -> key.substring(0, key.length() - ".title".length()))
            .map(key -> new SceneResult(records.getProperty(key + ".title"), records.getProperty(key + ".renderer"),
                records.getProperty(key + ".boot", "Untested"), records.getProperty(key + ".graphics", "Untested"),
                records.getProperty(key + ".audio", "Untested"), records.getProperty(key + ".saveLoad", "Untested"),
                records.getProperty(key + ".notes", ""), records.getProperty(key + ".tested", "")))
            .sorted(Comparator.comparing(SceneResult::scene).thenComparing(SceneResult::renderer)).toList();
    }

    static synchronized void saveScene(String hash, SceneResult scene) throws IOException {
        String identity = scene.scene() + "\0" + scene.renderer();
        String key = hash + ".scene." + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Properties before = (Properties) records.clone();
        records.setProperty(key + ".title", scene.scene());
        records.setProperty(key + ".renderer", scene.renderer());
        records.setProperty(key + ".boot", scene.boot());
        records.setProperty(key + ".graphics", scene.graphics());
        records.setProperty(key + ".audio", scene.audio());
        records.setProperty(key + ".saveLoad", scene.saveLoad());
        records.setProperty(key + ".notes", scene.notes());
        records.setProperty(key + ".tested", Instant.now().toString());
        try {
            save();
        } catch (IOException error) {
            records.clear();
            records.putAll(before);
            throw error;
        }
    }

    private static void save() throws IOException {
        Path temp = Files.createTempFile(FILE.toAbsolutePath().getParent(), "compatibility-", ".tmp");
        try {
            try (OutputStream out = Files.newOutputStream(temp)) { records.store(out, "KernelN64 local compatibility notes; exact ROM hashes"); }
            try { Files.move(temp, FILE, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException error) { Files.move(temp, FILE, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }
}
