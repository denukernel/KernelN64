package kerneln64.scripting;

import kerneln64.Main;
import kerneln64.cpu.Cpu;
import kerneln64.ui.RomLifecycle;
import org.luaj.vm2.Globals;
import org.luaj.vm2.LuaError;
import org.luaj.vm2.LuaTable;
import org.luaj.vm2.LuaValue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;

/** Stages cartridge edits on a clean image before starting a replacement CPU. */
public final class LuaMixins {
    private static final int MAX_ROM = 64 * 1024 * 1024;
    private static final int MAX_TRANSFER = 4 * 1024 * 1024;
    private static final AtomicBoolean restarting = new AtomicBoolean();
    private static volatile Applied applied = new Applied(null, List.of());

    private record Applied(Cpu cpu, List<LuaScripts.Script> scripts) {}

    public record Prepared(Globals globals, LuaScripts.Budget budget, List<LuaValue> boot) {
        void start() {
            for (LuaValue callback : boot) callback.call();
        }
    }

    private LuaMixins() {}

    static boolean declared(LuaScripts.Script script) {
        return declared(script.source());
    }

    static boolean declared(String source) {
        return source.lines().findFirst().orElse("").strip().equals("-- @mixin");
    }

    static boolean applied(Cpu cpu, String id) {
        return installed(cpu).stream().anyMatch(script -> script.id().equals(id));
    }

    static boolean applied(Cpu cpu) {
        return !installed(cpu).isEmpty();
    }

    static List<LuaScripts.Script> installed(Cpu cpu) {
        var current = applied;
        return current.cpu() == cpu ? current.scripts() : List.of();
    }

    /** Called under the ROM lifecycle lock just before the CPU starts. */
    public static void bind(Cpu cpu, List<LuaScripts.Script> scripts) {
        applied = new Applied(cpu, scripts.stream().filter(LuaMixins::declared).toList());
    }

    static void checkIdle() {
        if (restarting.get()) throw new IllegalStateException("Wait for the Lua mixin ROM restart to finish.");
    }

    static Future<?> replace(Cpu cpu, LuaScripts.Script script, List<String> order) {
        return change(cpu, scripts -> {
            var next = new ArrayList<>(scripts);
            int index = 0;
            while (index < next.size() && !next.get(index).id().equals(script.id())) index++;
            if (index == next.size()) next.add(script);
            else next.set(index, script);
            if (!order.isEmpty()) next.sort(java.util.Comparator.comparingInt(item -> {
                int position = order.indexOf(item.id());
                return position < 0 ? Integer.MAX_VALUE : position;
            }));
            return next;
        });
    }

    static Future<?> stop(Cpu cpu, String id) {
        return change(cpu, scripts -> scripts.stream().filter(script -> !script.id().equals(id)).toList());
    }

    static Future<?> change(Cpu cpu, UnaryOperator<List<LuaScripts.Script>> edit) {
        if (!restarting.compareAndSet(false, true)) throw new IllegalStateException("A Lua mixin ROM restart is in progress.");
        // Capture pending launches as well as running sessions so a second edit before VI
        // initialization cannot accidentally drop scripts from the first restart.
        var task = new FutureTask<Void>(() -> {
            try {
                synchronized (Main.class) {
                    if (Main.cpu != cpu || Main.currentRomFile == null)
                        throw new IllegalStateException("The active ROM changed.");
                    var scripts = List.copyOf(edit.apply(LuaScripts.restartDefinitions(cpu)));
                    if (scripts.size() > LuaScripts.MAX_SCRIPTS)
                        throw new IllegalArgumentException("Use at most 32 scripts.");
                    var mixins = new LinkedHashMap<String, Prepared>();
                    byte[] image = null;
                    if (scripts.stream().anyMatch(LuaMixins::declared)) {
                        var staged = new Image(RomLifecycle.originalRomImage(), RomLifecycle.originalRomHash());
                        for (var script : scripts) {
                            if (declared(script)) mixins.put(script.id(), prepare(script, staged));
                        }
                        image = staged.bytes();
                    }
                    RomLifecycle.restartWithMixins(cpu, image, scripts, mixins);
                }
                return null;
            } finally {
                restarting.set(false);
            }
        });
        Thread worker = new Thread(task, "Lua mixin restart");
        worker.setDaemon(true);
        worker.start();
        return task;
    }

    static Prepared prepare(LuaScripts.Script script, Image image) {
        var globals = new Globals();
        var budget = new LuaScripts.Budget(null);
        LuaScripts.installLibraries(globals, budget);
        globals.set("print", LuaValue.NIL);
        if (script.folder() != null) script.folder().installAssets(globals);
        var api = new LuaTable();
        var romHooks = new ArrayList<LuaValue>();
        var bootHooks = new ArrayList<LuaValue>();
        var declaring = new AtomicBoolean(true);
        LuaApi.bind(api, "onrom", args -> register(declaring.get(), romHooks, args.arg1()));
        LuaApi.bind(api, "onboot", args -> register(declaring.get(), bootHooks, args.arg1()));
        globals.set("mixin", api);
        String chunk = "@" + (script.folder() == null ? script.name() : script.folder().entryName());
        try {
            budget.begin(LuaScripts.Budget.DEFAULT);
            globals.load(script.source(), chunk).call();
            budget.verify();
            declaring.set(false);
            if (romHooks.isEmpty()) throw new LuaError("register at least one mixin.onrom callback");
            var cartridge = new Cartridge(image);
            try {
                var rom = cartridge.table();
                budget.begin(LuaScripts.Budget.FRAME);
                for (LuaValue hook : romHooks) hook.call(rom);
                budget.verify();
            } finally {
                cartridge.image = null;
            }
            return new Prepared(globals, budget, List.copyOf(bootHooks));
        } catch (RuntimeException | LuaScripts.ScriptAbort | StackOverflowError failure) {
            throw new IllegalArgumentException(script.name() + ": " + LuaDiagnostics.failure(failure), failure);
        }
    }

    private static LuaValue register(boolean declaring, List<LuaValue> hooks, LuaValue callback) {
        if (!declaring) throw new LuaError("register mixin callbacks in the entry script");
        if (hooks.size() == 32) throw new LuaError("at most 32 callbacks of each kind per mixin");
        hooks.add(callback.checkfunction());
        return LuaValue.NONE;
    }

    static final class Image {
        private byte[] data;
        private int size;
        private final String hash;

        Image(byte[] data, String hash) {
            this.data = data;
            size = data.length;
            this.hash = hash;
        }

        byte[] bytes() {
            return data.length == size ? data : Arrays.copyOf(data, size);
        }
    }

    private static final class Cartridge {
        private Image image;
        private long transferred;

        Cartridge(Image image) {
            this.image = image;
        }

        private Image image() {
            if (image == null) throw new LuaError("cartridge access requires a mixin.onrom callback");
            return image;
        }

        LuaTable table() {
            var rom = new LuaTable();
            LuaApi.bind(rom, "size", args -> LuaValue.valueOf(image().size));
            LuaApi.bind(rom, "basehash", args -> LuaValue.valueOf(image().hash));
            LuaApi.bind(rom, "read", args -> {
                Image target = image();
                long offset = LuaApi.integer(args.arg1());
                long length = LuaApi.integer(args.arg(2));
                checkRange(target, offset, length);
                transfer(length);
                return LuaValue.valueOf(Arrays.copyOfRange(target.data, (int) offset, (int) (offset + length)));
            });
            LuaApi.bind(rom, "write", args -> {
                Image target = image();
                long offset = LuaApi.integer(args.arg1());
                var bytes = args.checkstring(2);
                if (offset < 4) throw new LuaError("the cartridge format word is read-only");
                checkRange(target, offset, bytes.length());
                transfer(bytes.length());
                bytes.copyInto(0, target.data, (int) offset, bytes.length());
                return LuaValue.NONE;
            });
            LuaApi.bind(rom, "append", args -> {
                Image target = image();
                var bytes = args.checkstring(1);
                long alignment = args.isnoneornil(2) ? 16 : LuaApi.integer(args.arg(2));
                if (alignment < 4 || alignment > 4096 || (alignment & (alignment - 1)) != 0)
                    throw new LuaError("alignment must be a power of two from 4 to 4096");
                long offset = (target.size + alignment - 1) & -alignment;
                long end = (offset + bytes.length() + 3) & ~3L;
                if (bytes.length() < 1 || bytes.length() > MAX_TRANSFER || end > MAX_ROM)
                    throw new LuaError("append requires 1 byte to 4 MiB within a 64 MiB cartridge");
                transfer(bytes.length());
                if (end > target.data.length) {
                    int capacity = Math.min(MAX_ROM, Math.max((int) end, target.data.length * 2));
                    target.data = Arrays.copyOf(target.data, capacity);
                }
                bytes.copyInto(0, target.data, (int) offset, bytes.length());
                target.size = (int) end;
                return LuaValue.valueOf((int) offset);
            });
            return rom;
        }

        private static void checkRange(Image target, long offset, long length) {
            if (offset < 0 || length < 1 || length > MAX_TRANSFER || offset > target.size - length)
                throw new LuaError("cartridge range must be inside the image and at most 4 MiB");
        }

        private void transfer(long length) {
            transferred += length;
            if (transferred > 16L * 1024 * 1024)
                throw new LuaError("a mixin can transfer up to 16 MiB during cartridge staging");
        }
    }
}
