package kerneln64.scripting;

import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaString;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;
import org.luaj.vm2.Varargs;
import org.luaj.vm2.lib.OneArgFunction;
import org.luaj.vm2.lib.VarArgFunction;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Read-only snapshot of an explicitly selected mod folder. Lua never opens host files. */
public final class LuaModFolder {
    private static final int MAX_FILE = 4 * 1024 * 1024;
    private static final int MAX_FOLDER = 16 * 1024 * 1024;
    private static final int MAX_ENTRIES = 4096;
    private static final int MAX_PATCH = 4096;
    private final Map<String, String> sources;
    private final Map<String, LuaString> binaries;
    private final String entry;
    private final Path root;

    private LuaModFolder(Map<String, String> sources, Map<String, LuaString> binaries, String entry, Path root) {
        this.sources = Map.copyOf(sources);
        this.binaries = Map.copyOf(binaries);
        this.entry = entry;
        this.root = root;
    }

    public static LuaModFolder read(Path directory, Path entryFile) throws IOException {
        Path root = directory.toRealPath();
        Path selected = entryFile.toRealPath();
        if (!selected.startsWith(root) || !hasExtension(selected, ".lua")) {
            throw new IOException("Choose a Lua entry script inside the selected mod folder");
        }
        String entry = key(root, selected);
        Map<String, String> sources = new HashMap<>();
        Map<String, LuaString> binaries = new HashMap<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            private int entries;
            private int bytes;

            private void count() throws IOException {
                if (++entries > MAX_ENTRIES) throw new IOException("Mod folder exceeds 4096 filesystem entries");
            }

            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                count();
                return dir.toRealPath().startsWith(root) ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                count();
                boolean lua = hasExtension(file, ".lua");
                if (!attrs.isRegularFile() || (!lua && !hasExtension(file, ".bin"))) return FileVisitResult.CONTINUE;
                Path realFile = file.toRealPath();
                if (!realFile.startsWith(root)) return FileVisitResult.CONTINUE;
                String name = key(root, file);
                int limit = Math.min(lua ? 4 * LuaScripts.MAX_SOURCE : MAX_FILE, MAX_FOLDER - bytes);
                if (attrs.size() > limit) throw new IOException("Mod asset exceeds the size limit: " + name);
                byte[] data;
                try (InputStream input = Files.newInputStream(realFile, LinkOption.NOFOLLOW_LINKS)) {
                    data = input.readNBytes(limit + 1);
                }
                if (data.length > limit) throw new IOException("Mod asset exceeds the size limit: " + name);
                bytes += data.length;
                if (lua) {
                    String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
                    if (source.startsWith("\ufeff")) source = source.substring(1);
                    if (source.length() > LuaScripts.MAX_SOURCE) throw new IOException("Lua module is too large: " + name);
                    sources.put(name, source);
                } else {
                    binaries.put(name, LuaString.valueOf(data));
                }
                return FileVisitResult.CONTINUE;
            }
        });
        if (!sources.containsKey(entry)) throw new IOException("Entry script was not found in the mod folder");
        return new LuaModFolder(sources, binaries, entry, root);
    }

    String entrySource() { return sources.get(entry); }
    String entryName() { return entry; }
    String moduleSource(String name) { return sources.get(name); }
    Path root() { return root; }

    private LuaTable assets(Globals globals) {
        LuaTable api = new LuaTable();
        api.set("require", new ModuleLoader(globals));
        api.set("read_bin", new OneArgFunction() {
            @Override public LuaValue call(LuaValue path) { return binary(path); }
        });
        globals.set("mod", api);
        return api;
    }

    void installAssets(Globals globals) {
        assets(globals);
    }

    void install(LuaScripts.Session session) {
        LuaValue existing = session.globals.get("mod");
        LuaTable api = existing.istable() ? existing.checktable() : assets(session.globals);
        api.set("patch_bin", new VarArgFunction() {
            @Override public Varargs invoke(Varargs args) {
                if (session.finishing) throw new LuaError("mod.patch_bin cannot run during onstop");
                LuaString data = binary(args.arg(2));
                long offset = args.arg(3).isnil() ? 0 : LuaApi.integer(args.arg(3));
                long count = args.arg(4).isnil() ? data.length() - offset : LuaApi.integer(args.arg(4));
                if (offset < 0 || offset > data.length() || count < 1 || count > MAX_PATCH || count > data.length() - offset) {
                    throw new LuaError("mod.patch_bin requires a valid asset slice of 1 to 4096 bytes");
                }
                int address = LuaApi.address(session, args.arg1(), (int) count);
                LuaPatches.writeBytes(session, address, data, (int) offset, (int) count);
                return valueOf((int) count);
            }
        });
        api.set("load_bin", new VarArgFunction() {
            @Override public Varargs invoke(Varargs args) {
                if (!session.instructionCallback || session.finishing) {
                    throw new LuaError("mod.load_bin requires an instruction callback for a game-owned buffer");
                }
                LuaString data = binary(args.arg(2));
                long offset = args.arg(3).isnil() ? 0 : LuaApi.integer(args.arg(3));
                long count = args.arg(4).isnil() ? data.length() - offset : LuaApi.integer(args.arg(4));
                if (offset < 0 || offset > data.length() || count < 1 || count > 65536 || count > data.length() - offset) {
                    throw new LuaError("mod.load_bin requires a valid asset slice of 1 to 65536 bytes");
                }
                int length = (int) count;
                int address = LuaApi.address(session, args.arg(1), length);
                byte[] bytes = new byte[length];
                data.copyInto((int) offset, bytes, 0, length);
                d3d11.framebuffer.D3DFramebuffers.write(address, length);
                session.memory.RDRAM.put(address, bytes, 0, length);
                for (int at = address & ~3; at < address + length; at += 4) session.cpu.invalidateCode(at);
                return valueOf(length);
            }
        });
    }

    private LuaString binary(LuaValue value) {
        String name = assetName(value.checkjstring(), ".bin");
        LuaString data = binaries.get(name);
        if (data == null) throw new LuaError("mod binary not found: " + name);
        return data;
    }

    private final class ModuleLoader extends OneArgFunction {
        private final Globals globals;
        private final Map<String, LuaValue> cache = new HashMap<>();

        ModuleLoader(Globals globals) {
            this.globals = globals;
            cache.put(entry, NIL);
        }

        @Override public LuaValue call(LuaValue value) {
            String name = assetName(value.checkjstring(), ".lua");
            LuaValue cached = cache.get(name);
            if (cached == NIL) throw new LuaError("circular mod import: " + name);
            if (cached != null) return cached;
            String source = sources.get(name);
            if (source == null) throw new LuaError("mod Lua module not found: " + name);
            cache.put(name, NIL);
            try {
                LuaValue result = globals.load(source, "@" + name).call();
                cache.put(name, result.isnil() ? TRUE : result);
                return cache.get(name);
            } finally {
                cache.remove(name, NIL);
            }
        }
    }

    private static String assetName(String path, String extension) {
        String name = path.replace('\\', '/');
        if (!name.toLowerCase(Locale.ROOT).endsWith(extension) || name.indexOf(':') >= 0 || name.indexOf('\0') >= 0) {
            throw new LuaError("use a mod-relative " + extension + " path");
        }
        for (String component : name.split("/", -1)) {
            if (component.isEmpty() || component.equals(".") || component.equals("..")) {
                throw new LuaError("use a mod-relative " + extension + " path");
            }
        }
        return name;
    }

    private static boolean hasExtension(Path path, String extension) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(extension);
    }

    private static String key(Path root, Path file) { return root.relativize(file).toString().replace('\\', '/'); }
}
