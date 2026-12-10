package kerneln64.scripting;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/** Local, per-ROM opt-in registrations, in the order they were enabled. */
final class LuaBootScripts {
    record Entry(String id, String name, String source, Path modRoot, String modEntry) {
        LuaScripts.Script load() throws IOException {
            LuaModFolder folder = modRoot == null ? null : LuaModFolder.read(modRoot, modRoot.resolve(modEntry));
            return new LuaScripts.Script(id, name, source, folder);
        }
    }

    private static String currentHash;
    private static String readError;
    private static Map<String, Entry> entries = new LinkedHashMap<>();
    private static final Map<String, String> failures = new LinkedHashMap<>();

    static synchronized List<LuaScripts.Script> prepare(String hash) {
        currentHash = hash;
        entries = new LinkedHashMap<>();
        failures.clear();
        readError = null;
        try {
            Properties data = new Properties();
            Path file = file(hash);
            if (Files.notExists(file)) return List.of();
            if (Files.size(file) > 8 * 1024 * 1024) throw new IOException("Boot list exceeds 8 MiB.");
            try (var reader = Files.newBufferedReader(file)) { data.load(reader); }
            Map<String, Entry> loaded = new LinkedHashMap<>();
            int count = Integer.parseInt(data.getProperty("count", "0"));
            if (count < 0 || count > LuaScripts.MAX_SCRIPTS) throw new IOException("Invalid boot script count.");
            for (int i = 0; i < count; i++) {
                String key = i + ".";
                String root = data.getProperty(key + "modRoot");
                String entry = data.getProperty(key + "modEntry");
                var script = new LuaScripts.Script(data.getProperty(key + "id"), data.getProperty(key + "name"),
                    data.getProperty(key + "source"));
                if (root != null && (entry == null || !Path.of(root).isAbsolute() || Path.of(entry).isAbsolute()))
                    throw new IOException("Invalid boot mod path.");
                Entry item = new Entry(script.id(), script.name(), script.source(), root == null ? null : Path.of(root), entry);
                if (loaded.putIfAbsent(item.id, item) != null) throw new IOException("Duplicate boot script ID.");
            }
            entries = loaded;
        } catch (IOException | RuntimeException error) {
            readError = "Could not read Lua boot list: " + error.getMessage();
            report(readError);
        }
        List<LuaScripts.Script> scripts = new ArrayList<>();
        for (Entry entry : entries.values()) {
            try { scripts.add(entry.load()); }
            catch (IOException | RuntimeException error) {
                String message = "Lua boot: " + entry.name + ": " + error.getMessage();
                failures.put(entry.id, message);
                report(message);
            }
        }
        return List.copyOf(scripts);
    }

    static synchronized List<Entry> entries(String hash) {
        return hash != null && hash.equals(currentHash) ? List.copyOf(entries.values()) : List.of();
    }

    static synchronized String error(String hash, String id) {
        if (hash == null || !hash.equals(currentHash)) return "";
        return readError == null ? failures.getOrDefault(id, "") : readError;
    }

    static synchronized void set(String hash, String id, LuaScripts.Script script) {
        if (script != null && LuaMixins.declared(script))
            throw new IllegalArgumentException("Start mixins explicitly from Lua Scripting.");
        if (hash == null || !Objects.equals(hash, currentHash)) throw new IllegalStateException("Open a ROM first.");
        if (readError != null) throw new IllegalStateException(readError);
        var next = new LinkedHashMap<>(entries);
        if (script == null) next.remove(id);
        else {
            LuaModFolder folder = script.folder();
            next.put(id, new Entry(id, script.name(), script.source(), folder == null ? null : folder.root(),
                folder == null ? null : folder.entryName()));
        }
        if (next.equals(entries)) return;
        if (next.size() > LuaScripts.MAX_SCRIPTS) throw new IllegalArgumentException("Use at most 32 boot scripts.");
        if (next.values().stream().mapToLong(item -> item.source.length()).sum() > 4L * LuaScripts.MAX_SOURCE)
            throw new IllegalArgumentException("Boot list exceeds 1 MiB of Lua source characters.");
        try { save(file(hash), next); }
        catch (IOException error) { throw new UncheckedIOException("Could not save Lua boot list", error); }
        entries = next;
        if (script == null) failures.remove(id);
    }

    private static Path file(String hash) {
        if (hash == null || !hash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("Invalid ROM hash.");
        return Path.of("lua", "boot", hash + ".properties");
    }

    private static void save(Path file, Map<String, Entry> next) throws IOException {
        Files.createDirectories(file.getParent());
        Properties data = new Properties();
        data.setProperty("count", Integer.toString(next.size()));
        int i = 0;
        for (Entry item : next.values()) {
            String key = i++ + ".";
            data.setProperty(key + "id", item.id);
            data.setProperty(key + "name", item.name);
            data.setProperty(key + "source", item.source);
            if (item.modRoot != null) {
                data.setProperty(key + "modRoot", item.modRoot.toString());
                data.setProperty(key + "modEntry", item.modEntry);
            }
        }
        Path temporary = Files.createTempFile(file.getParent(), "boot-", ".tmp");
        try {
            try (var writer = Files.newBufferedWriter(temporary)) { data.store(writer, "KernelN64 Lua boot scripts"); }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void report(String message) {
        System.err.println(message);
        LuaScripts.log(message);
    }
}
