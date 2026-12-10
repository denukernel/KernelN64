package kerneln64.scripting;

import kerneln64.Main;
import kerneln64.corruptor.CorruptorHooks;
import kerneln64.corruptor.CorruptorHooks.InstructionHook;
import kerneln64.corruptor.CorruptorHooks.Sm64Hook;
import kerneln64.cpu.Cpu;
import kerneln64.memory.Memory;
import org.luaj.vm2.*;
import org.luaj.vm2.compiler.LuaC;
import org.luaj.vm2.lib.*;
import org.luaj.vm2.lib.jse.JseMathLib;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import plugin.ControllerPlugin.Buttons;

/** Independent Lua VMs, dispatched in registration order at CPU boundaries. */
public final class LuaScripts {
    public static final int MAX_SOURCE = 262144, MAX_SCRIPTS = 32;
    private static volatile List<Session> active = List.of();
    private static final LinkedHashMap<String,Session> history = new LinkedHashMap<>();
    private static final AtomicLong stopEpoch = new AtomicLong();
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static long restoreVersion;
    private static volatile boolean pending;
    private static boolean fileWatcherStarted;
    private static int observedFrame;
    private record BootQueue(Cpu cpu, List<Script> scripts) {}
    private static volatile BootQueue bootQueue;
    public record Script(String id,String name,String source,LuaModFolder folder,Path sourceFile) {
        public Script(String id,String name,String source){this(id,name,source,null);}
        public Script(String id,String name,String source,LuaModFolder folder){this(id,name,source,folder,null);}
        public Script {
            Objects.requireNonNull(id);Objects.requireNonNull(name);Objects.requireNonNull(source);
            if(id.isBlank()||id.length()>256||name.isBlank()||name.length()>256)throw new IllegalArgumentException("invalid script name or id");
            if(source.length()>MAX_SOURCE)throw new IllegalArgumentException("script is too large (maximum 256k characters)");
        }
    }
    public record ScriptSnapshot(String id,String name,String status,String output,String errors) {}
    record ConsoleSnapshot(ScriptSnapshot snapshot, Script definition) {}
    public record ScriptStatus(String id,String name,String status) {}
    public record Snapshot(String status,String output) {}
    public static synchronized Snapshot snapshot(){return new Snapshot(active.size()+" script(s) running",String.join("\n",lines));}
    public static synchronized List<ScriptSnapshot> scripts(){
        return history.values().stream().map(s->new ScriptSnapshot(s.id,s.name,s.status,String.join("\n",s.lines),String.join("\n",s.errors))).toList();
    }
    public static synchronized List<ScriptStatus> statuses(){return history.values().stream().map(s->new ScriptStatus(s.id,s.name,s.status)).toList();}
    public static synchronized ScriptSnapshot script(String id){Session s=history.get(id);return s==null?null:new ScriptSnapshot(s.id,s.name,s.status,String.join("\n",s.lines),String.join("\n",s.errors));}
    static synchronized ConsoleSnapshot consoleSnapshot(String id) {
        ScriptSnapshot snapshot = script(id);
        return snapshot == null ? null : new ConsoleSnapshot(snapshot, history.get(id).definition);
    }
    static synchronized Script latestDefinition(String id) {
        Session session = history.get(id);
        return session == null ? null : session.definition;
    }
    public static synchronized List<Script> definitions(){return active.stream().map(s->s.definition).toList();}
    public static synchronized void clearLog(){lines.clear();for(Session s:history.values()){s.lines.clear();s.errors.clear();}}
    public static synchronized void clearLog(String id){Session s=history.get(id);if(s!=null){s.lines.clear();s.errors.clear();}}
    private static void append(ArrayDeque<String> buffer,String text){if(buffer.size()==500)buffer.removeFirst();buffer.addLast(text.length()>1024?text.substring(0,1024)+"...":text);}
    static synchronized void log(String text){append(lines,text);}
    static synchronized void log(Session session,String text){append(session.lines,text);append(lines,"["+session.name+"] "+text);}
    private static synchronized void error(Session session,String text){
        if (session.errors.size() == 500) session.errors.removeFirst();
        session.errors.addLast(LuaDiagnostics.limitReport(text));
        append(lines,"["+session.name+"] "+text);
    }
    public static boolean running(){return !active.isEmpty();}
    public static boolean frameInterpolationEnabled() {
        boolean enabled = false;
        for (Session session : active) {
            if (!session.stopRequested && session.frameInterpolation != null)
                enabled = session.frameInterpolation;
        }
        return enabled;
    }
    public static Future<?> run(String source,String name){return run(new Script(UUID.randomUUID().toString(),name==null?"editor.lua":name,source));}
    public static Future<?> run(Script script){
        return runSelected(script, List.of());
    }
    /** Restore the preview baseline and start its Lua script at the same CPU boundary. */
    public static void startPreview(Cpu cpu, Script preview, Runnable restoreBaseline) {
        verifyPreviewBoundary(cpu);
        if (LuaMixins.declared(preview)) throw new IllegalArgumentException("Run mixins from Lua Scripting.");
        long epoch = stopEpoch.get();
        if (active.size() >= MAX_SCRIPTS && active.stream().noneMatch(s -> s.id.equals(preview.id())))
            throw new IllegalStateException("at most 32 scripts may run together");
        restoreBaseline.run();
        start(cpu, preview, epoch, List.of());
        if (!previewRunning(cpu, preview.id())) {
            ScriptSnapshot snapshot = script(preview.id());
            String errors = snapshot == null ? "" : snapshot.errors();
            throw new IllegalStateException(errors.isBlank() ? "the lua preview did not start" : errors);
        }
    }

    public static void stopPreview(Cpu cpu, String id) {
        verifyPreviewBoundary(cpu);
        for (Session session : active) {
            if (session.cpu == cpu && session.id.equals(id)) finish(session, "stopped");
        }
    }

    public static boolean previewRunning(Cpu cpu, String id) {
        return active.stream().anyMatch(s -> s.cpu == cpu && s.id.equals(id) && !s.stopRequested);
    }

    private static void verifyPreviewBoundary(Cpu cpu) {
        if (cpu != Main.cpu || !cpu.running || Thread.currentThread() != cpu.emuThread)
            throw new IllegalStateException("the active emulation session changed");
    }

    /** Capture the preset before the old CPU ends its Lua sessions. */
    public static Script captureDisplayListSeverity(Cpu cpu, String romHash) {
        for (Session session : active) {
            if (session.cpu == cpu && !session.stopRequested && displayListSeverity(session.definition))
                return session.definition;
        }
        for (LuaBootScripts.Entry entry : LuaBootScripts.entries(romHash)) {
            if (!severityName(entry.name()) && !severityName(entry.modEntry())) continue;
            try { return entry.load(); }
            catch (IOException | RuntimeException error) { log("Lua boot: " + entry.name() + ": " + error.getMessage()); }
        }
        return null;
    }

    private static boolean displayListSeverity(Script script) {
        if (script.folder() != null) return severityName(script.folder().entryName());
        if (script.sourceFile() != null) return severityName(script.sourceFile().getFileName().toString());
        return severityName(script.name());
    }

    private static boolean severityName(String path) {
        if (path == null) return false;
        int separator = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return "sm64-display-list-severity.lua".equalsIgnoreCase(path.substring(separator + 1));
    }

    public static BooleanSupplier prepareBoot(Cpu cpu, String romHash, Script resumedSeverity) {
        return prepareBoot(cpu, romHash, resumedSeverity, null, Map.of());
    }

    public static BooleanSupplier prepareBoot(Cpu cpu, String romHash, Script resumedSeverity,
                                              List<Script> restartScripts, Map<String, LuaMixins.Prepared> mixins) {
        List<Script> scripts = new ArrayList<>(LuaBootScripts.prepare(romHash));
        if (resumedSeverity != null) {
            scripts.removeIf(script -> script.id().equals(resumedSeverity.id()) || displayListSeverity(script));
            scripts.add(resumedSeverity);
        }
        scripts.removeIf(LuaMixins::declared);
        if (restartScripts != null) {
            scripts.clear();
            scripts.addAll(restartScripts);
        }
        if (scripts.isEmpty()) return null;
        BootQueue queue = new BootQueue(cpu, List.copyOf(scripts));
        bootQueue = queue;
        long epoch = stopEpoch.get();
        long bootRestoreVersion = restoreVersion;
        return () -> {
            if (Main.cpu == cpu && cpu.running && epoch == stopEpoch.get()
                    && restoreVersion == bootRestoreVersion && !Main.video.hasConfiguredVideoInterrupt()) return false;
            try {
                for (Script script : scripts) {
                    if (Main.cpu != cpu || !cpu.running || epoch != stopEpoch.get()) break;
                    if (startedOn(cpu, script.id())) continue;
                    try { start(cpu, script, epoch, List.of(), mixins.get(script.id())); }
                    catch (RuntimeException error) { log("Lua boot: " + script.name() + ": " + error.getMessage()); }
                }
            } finally {
                if (bootQueue == queue) bootQueue = null;
            }
            return true;
        };
    }

    static List<Script> restartDefinitions(Cpu cpu) {
        var scripts = new LinkedHashMap<String, Script>();
        BootQueue queue = bootQueue;
        if (queue != null && queue.cpu() == cpu) {
            for (Script script : queue.scripts()) scripts.put(script.id(), script);
        }
        for (Session session : active) {
            if (session.cpu == cpu && !session.stopRequested) scripts.put(session.id, session.definition);
        }
        for (Script script : LuaMixins.installed(cpu)) scripts.putIfAbsent(script.id(), script);
        return List.copyOf(scripts.values());
    }

    private static synchronized boolean startedOn(Cpu cpu, String id) {
        Session session = history.get(id);
        return session != null && session.cpu == cpu;
    }
    static Future<?> runSelected(Script script, List<String> order){
        LuaMixins.checkIdle();
        Cpu cpu=requireCpu();long epoch=stopEpoch.get();
        List<String> positions = List.copyOf(order);
        if (LuaMixins.declared(script) || LuaMixins.applied(cpu, script.id()))
            return LuaMixins.replace(cpu, script, positions);
        return cpu.submitCommand(()->{
            if(Main.cpu==cpu&&cpu.running&&epoch==stopEpoch.get())start(cpu,script,epoch,positions);
        });
    }
    static Future<?> stopSelected(String id) {
        LuaMixins.checkIdle();
        Cpu current = Main.cpu;
        if (current != null && LuaMixins.applied(current, id)) return LuaMixins.stop(current, id);
        Cpu cpu = requireCpu();
        synchronized (LuaScripts.class) {
            for (Session session : active) {
                if (session.cpu == cpu && session.id.equals(id)) session.stopRequested = true;
            }
            wake();
        }
        return cpu.submitCommand(() -> {
            for (Session session : active) {
                if (session.cpu == cpu && session.id.equals(id)) finish(session, "stopped");
            }
        });
    }
    /** Validate the complete group before stopping anything; start in saved order. */
    public static Future<?> runGroup(List<Script> scripts){
        LuaMixins.checkIdle();
        List<Script> group=validateGroup(scripts);Cpu cpu=requireCpu();
        if (LuaMixins.applied(cpu) || group.stream().anyMatch(LuaMixins::declared))
            return LuaMixins.change(cpu, previous -> group);
        requestStop();long epoch=stopEpoch.get();
        return cpu.submitCommand(()->{
            if(Main.cpu!=cpu||!cpu.running||epoch!=stopEpoch.get())return;
            for(Session s:reversedActive())finish(s,"stopped");
            for(Script script:group){if(epoch!=stopEpoch.get())break;start(cpu,script,epoch,List.of());}
        });
    }

    static Future<?> stopAll() {
        LuaMixins.checkIdle();
        Cpu cpu = Main.cpu;
        if (cpu != null && LuaMixins.applied(cpu)) return LuaMixins.change(cpu, scripts -> List.of());
        requestStop();
        return CompletableFuture.completedFuture(null);
    }
    static List<Script> validateGroup(List<Script> scripts){
        List<Script> group=List.copyOf(scripts);Set<String> ids=new HashSet<>();long size=0;
        if(group.isEmpty()||group.size()>MAX_SCRIPTS)throw new IllegalArgumentException("use 1-32 scripts per group");
        for(Script script:group){if(!ids.add(script.id()))throw new IllegalArgumentException("duplicate script id");size+=script.source().length();}
        if(size>4L*MAX_SOURCE)throw new IllegalArgumentException("group is too large (maximum 1m source characters)");
        return group;
    }
    static Future<?> movieFile(String id, java.nio.file.Path file, boolean save) {
        Cpu cpu = requireCpu();
        return cpu.submitCommand(() -> {
            Session session = active.stream().filter(item -> item.id.equals(id) && item.cpu == cpu && !item.stopRequested)
                .findFirst().orElseThrow(() -> new IllegalStateException("Run the selected script first"));
            try {
                if (save) session.movies.exportFile(file);
                else session.movies.importFile(file);
                log(session, save ? "Replay exported" : "Replay imported");
            } catch (java.io.IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        });
    }

    private static Cpu requireCpu(){Cpu cpu=Main.cpu;if(cpu==null||!cpu.running||Main.currentRomHash==null)throw new IllegalStateException("open a rom first");return cpu;}

    static String readScriptFile(Path path) throws IOException {
        byte[] data;
        try (var input = Files.newInputStream(path)) {
            data = input.readNBytes(4 * MAX_SOURCE + 1);
        }
        if (data.length > 4 * MAX_SOURCE) throw new IOException("Script file is too large");
        String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        if (source.length() > MAX_SOURCE) throw new IOException("Script is too large");
        return source;
    }

    private static synchronized void startFileWatcher() {
        if (fileWatcherStarted) return;
        ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "Lua file reload");
            thread.setDaemon(true);
            return thread;
        });
        watcher.scheduleWithFixedDelay(LuaScripts::pollScriptFiles, 500, 500, TimeUnit.MILLISECONDS);
        fileWatcherStarted = true;
    }

    private static void pollScriptFiles() {
        for (Session session : active) {
            Path path = session.definition.sourceFile();
            if (path == null || session.stopRequested || !session.cpu.running) continue;
            String source;
            try {
                source = readScriptFile(path);
                session.fileReadError = null;
            } catch (NoSuchFileException removedDuringSave) {
                session.observedFileSource = null;
                continue;
            } catch (IOException | SecurityException failure) {
                session.observedFileSource = null;
                String message = failure.toString();
                if (!message.equals(session.fileReadError)) {
                    session.fileReadError = message;
                    error(session, "Automatic reload: " + message);
                }
                continue;
            }

            // Wait for two matching reads so a save in progress is less likely to be run.
            if (!source.equals(session.observedFileSource)) {
                session.observedFileSource = source;
                continue;
            }
            if (source.equals(session.rejectedFileSource) || source.equals(session.definition.source())) continue;
            if (session.fileReload != null && !session.fileReload.isDone()) continue;
            LuaDiagnostics.Problem problem = LuaDiagnostics.compile(source);
            if (problem != null) {
                session.rejectedFileSource = source;
                error(session, "Automatic reload skipped: " + LuaDiagnostics.syntaxText(problem));
                continue;
            }

            Script replacement = new Script(session.id, session.name, source, null, path);
            if (LuaMixins.declared(replacement)) {
                session.rejectedFileSource = source;
                error(session, "Run the edited mixin explicitly to restart the ROM.");
                continue;
            }
            long epoch = stopEpoch.get();
            Cpu cpu = session.cpu;
            session.fileReload = cpu.submitCommand(() -> {
                if (Main.cpu != cpu || !cpu.running || epoch != stopEpoch.get()
                        || session.stopRequested || !active.contains(session)
                        || !source.equals(session.observedFileSource)) return;
                start(cpu, replacement, epoch, List.of());
            });
        }
    }

    private static void start(Cpu cpu,Script script,long epoch,List<String> order){
        start(cpu, script, epoch, order, null);
    }

    private static void start(Cpu cpu, Script script, long epoch, List<String> order, LuaMixins.Prepared mixin){
        int previous = active.size();
        for (int index = 0; index < active.size(); index++) {
            Session existing = active.get(index);
            if (existing.id.equals(script.id())) {
                previous = index;
                finish(existing, "restarted");
                break;
            }
        }
        if(active.size()>=MAX_SCRIPTS)throw new IllegalStateException("at most 32 scripts may run together");
        Session session=new Session(cpu,script,mixin);
        synchronized(LuaScripts.class){
            if(epoch!=stopEpoch.get())return;
            history.remove(session.id);history.put(session.id,session);
            List<Session> next=new ArrayList<>(active);next.add(previous,session);
            if (!order.isEmpty()) next.sort(Comparator.comparingInt(item -> {
                int index = order.indexOf(item.id);
                return index < 0 ? Integer.MAX_VALUE : index;
            }));
            active=List.copyOf(next);
            while(history.size()>64){String oldest=history.entrySet().stream().filter(e->!active.contains(e.getValue())).map(Map.Entry::getKey).findFirst().orElse(null);if(oldest==null)break;history.remove(oldest);}
        }
        String chunk = "@" + (script.folder() == null ? session.name : script.folder().entryName());
        if (mixin == null) session.execute(()->session.globals.load(script.source(),chunk).call());
        else session.execute(mixin::start);
        if (mixin == null && script.sourceFile() != null && active.contains(session)) startFileWatcher();
        pending=true;
    }
    /** Visible immediately to instruction hooks, including a VM currently inside Lua. */
    public static synchronized void requestStop(){stopEpoch.incrementAndGet();for(Session s:active)s.stopRequested=true;pending=true;}
    static void wake() { pending = true; }
    static synchronized List<LuaWatches.Reading> watches(String id) {
        Session session = history.get(id);
        return session == null ? List.of() : session.watches.readings;
    }
    static List<LuaOverlay.Drawing> overlayDrawings() {
        return active.stream().filter(session -> !session.stopRequested)
                .flatMap(session -> session.overlay.drawings.stream()).toList();
    }
    public static void service(Cpu cpu){
        int currentFrame=Main.video.currentFrame;
        if(!pending&&currentFrame==observedFrame)return;
        pending=false;observedFrame=currentFrame;
        LuaMovies.service(currentFrame);
        long version=restoreVersion;
        for(Session session:reversedActive())if(session.cpu==cpu&&session.stopRequested)finish(session,"stopped");
        for(Session session:active){
            if(session.cpu!=cpu||!active.contains(session))continue;
            if(session.stopRequested){finish(session,"stopped");continue;}
            if(session.stateRestored){
                session.stateRestored=false;session.lastFrame=Main.video.currentFrame;
                if(!session.onLoad.isnil())session.execute(()->session.onLoad.call());
            }
            if(restoreVersion!=version)break;
            if(!active.contains(session)||session.stateRestored||cpu.isPaused())continue;
            int frame=Main.video.currentFrame;
            if(frame!=session.lastFrame){
                session.lastFrame=frame;
                session.execute(() -> {
                    session.watches.sample(session, frame);
                    if (!session.stateRestored && !session.stopRequested && !session.onFrame.isnil()) {
                        session.onFrame.call(LuaValue.valueOf(frame));
                    }
                }, true, Budget.FRAME);
            }
            if(restoreVersion!=version)break;
        }
    }
    public static void stateRestored(){
        LuaPatches.stateRestored();
        LuaMovies.stateRestored();
        if (Main.video.gfxPlugin instanceof kernel64gl.Kernel64GLPlugin renderer)
            renderer.resetInterpolation();
        restoreVersion++;
        pending=true;
        for(Session s:active){
            s.stateRestored=true;
            Arrays.fill(s.inputs,null);
            s.watches.reset();
            s.overlay.reset();
        }
    }
    public static void runCorruptorHook(Cpu cpu, Sm64Hook hook, Varargs arguments) {
        for (Session session : active) {
            LuaValue callback = session.corruptorHooks.callback(hook);
            if (callback != null && session.cpu == cpu
                    && !session.stateRestored && !session.stopRequested) {
                session.execute(() -> callback.invoke(arguments), false);
            }
        }
    }
    public static void runInstructionHook(Cpu cpu, int pc, int fetched) {
        for (Session session : active) {
            if (session.cpu != cpu || session.stateRestored || session.stopRequested) continue;
            InstructionHook hook = session.corruptorHooks.instruction(pc, fetched);
            if (hook != null) session.runInstruction(hook);
        }
    }
    static void runPluginTask(Cpu cpu, boolean video, int address, int length) {
        for (Session session : active) {
            if (!session.acceptsPluginTask(cpu)) continue;
            LuaValue callback = video ? session.onVideoTask : session.onAudioTask;
            if (callback.isnil()) continue;
            session.execute(() -> {
                session.pluginCallback = true;
                try {
                    callback.call(LuaValue.valueOf((double) Integer.toUnsignedLong(address)),
                            LuaValue.valueOf((double) Integer.toUnsignedLong(length)));
                } finally {
                    session.pluginCallback = false;
                }
            }, false);
        }
    }

    static LuaPluginHooks.VideoOverrides videoOverrides(Cpu cpu) {
        Boolean lighting = null;
        Boolean hallOfMirrors = null;
        Map<Integer, Integer> colors = null;
        for (Session session : active) {
            if (!session.acceptsPluginTask(cpu)) continue;
            if (session.vertexLighting != null) lighting = session.vertexLighting;
            if (session.hallOfMirrors != null) hallOfMirrors = session.hallOfMirrors;
            if (!session.videoColors.isEmpty()) {
                if (colors == null) colors = new HashMap<>();
                colors.putAll(session.videoColors);
            }
        }
        if (lighting == null && hallOfMirrors == null && colors == null) return LuaPluginHooks.VideoOverrides.NONE;
        return new LuaPluginHooks.VideoOverrides(lighting, hallOfMirrors, colors == null ? Map.of() : Map.copyOf(colors));
    }
    public static void stopped(Cpu cpu){
        stopEpoch.incrementAndGet();
        BootQueue queue = bootQueue;
        if (queue != null && queue.cpu() == cpu) bootQueue = null;
        for(Session s:reversedActive())if(s.cpu==cpu)finish(s,"rom ended");
    }
    public static void applyInput(int controller,Buttons keys){
        if(controller<0||controller>=4)return;
        for(Session s:active){
            if(s.stopRequested)continue;
            Input input=s.inputs[controller];
            if(input!=null){keys.value=(keys.value&~input.mask)|input.value;if(input.x!=null)keys.setXAxis(input.x.byteValue());if(input.y!=null)keys.setYAxis(input.y.byteValue());}
        }
    }
    public static void controllerPoll(int controller, Buttons keys) {
        applyInput(controller, keys);
        LuaMovies.poll(controller, keys);
    }
    private static List<Session> reversedActive(){List<Session> result=new ArrayList<>(active);Collections.reverse(result);return result;}
    record Input(int mask,int value,Integer x,Integer y) {}
    private static void finish(Session session,String why){
        synchronized(LuaScripts.class){
            if(!active.contains(session))return;
            List<Session> next=new ArrayList<>(active);next.remove(session);active=List.copyOf(next);
            session.status=why;
        }
        Arrays.fill(session.inputs,null);session.stopRequested=false;session.prints=session.ioCalls=0;session.finishing=true;
        if (!session.onTexture.isnil()) LuaPluginHooks.invalidateTextures();
        try{if(!session.onStop.isnil()){session.budget.begin(Budget.DEFAULT);session.onStop.call();session.budget.verify();}}
        catch(RuntimeException|ScriptAbort|StackOverflowError failure){error(session,"onstop: "+LuaDiagnostics.failure(failure));}
        finally{
            try{LuaPatches.release(session);}
            finally{
                session.corruptorHooks.close();
                session.movies.discard();
                session.checkpoints.clear();
                session.watches.clear();
                session.overlay.reset();
                session.finishing=false;
            }
        }
        log(session,why);
    }
    static final class ScriptAbort extends Error{ScriptAbort(String message){super(message);}}
    static void installLibraries(Globals globals, Budget budget) {
        globals.load(new BaseLib());globals.load(new PackageLib());globals.load(new TableLib());globals.load(new StringLib());globals.load(new JseMathLib());globals.load(new Bit32Lib());globals.load(budget);
        LoadState.install(globals);LuaC.install(globals);
        for(String unavailable:new String[]{"io","os","luajava","debug","package","require","dofile","loadfile","load","collectgarbage","coroutine"})globals.set(unavailable,LuaValue.NIL);
    }
    static List<Session> pluginSessions() {
        return active;
    }

    static void finishPluginCallbacks(Cpu cpu) {
        for (Session session : active) {
            if (session.cpu == cpu && session.stopRequested) {
                finish(session, session.pluginFailure == null ? "stopped" : session.pluginFailure);
            }
        }
    }

    static final class Session {
        final Cpu cpu;final Memory memory;final String id,name;final Script definition;final Globals globals;
        final Budget budget;final Input[] inputs=new Input[4];
        final LuaWatches watches = new LuaWatches();
        final LuaOverlay overlay = new LuaOverlay();
        final LuaCheckpoints checkpoints = new LuaCheckpoints();
        final LuaMovies movies = new LuaMovies(this);
        final CorruptorHooks corruptorHooks = new CorruptorHooks();
        final ArrayDeque<String> lines=new ArrayDeque<>(),errors=new ArrayDeque<>();
        LuaValue onFrame=LuaValue.NIL,onLoad=LuaValue.NIL,onStop=LuaValue.NIL;
        LuaValue onVideoTask = LuaValue.NIL, onAudioTask = LuaValue.NIL;
        Boolean vertexLighting;
        Boolean hallOfMirrors;
        final Map<Integer, Integer> videoColors = new HashMap<>();
        boolean pluginCallback;
        boolean transformCallback;
        String pluginFailure;
        final Map<Integer, LuaValue> videoCommands = new HashMap<>();
        final Map<Integer, LuaPluginTransforms.DisplayListMode> displayListModes = new HashMap<>();
        LuaValue onDisplayList = LuaValue.NIL;
        final Map<Integer, LuaValue> audioCommands = new HashMap<>();
        LuaValue onVertices = LuaValue.NIL, onTexture = LuaValue.NIL, onSamples = LuaValue.NIL;
        Boolean frameInterpolation;
        volatile boolean stopRequested;
        volatile String status="running";
        // File polling runs on one background thread. The queued CPU command rechecks the observed revision.
        volatile String observedFileSource;
        String rejectedFileSource, fileReadError;
        Future<?> fileReload;
        boolean stateRestored,finishing,instructionCallback;int lastFrame,prints,ioCalls;
        Session(Cpu cpu, Script script) { this(cpu, script, null); }
        Session(Cpu cpu,Script script,LuaMixins.Prepared mixin){
            this.cpu=cpu;memory=Main.mem;definition=script;id=script.id();name=script.name();lastFrame=Main.video.currentFrame;
            globals = mixin == null ? new Globals() : mixin.globals();
            budget = mixin == null ? new Budget(this) : mixin.budget();
            if (mixin == null) installLibraries(globals, budget);
            else budget.session = this;
            LuaApi.install(this);
            if (script.folder() != null) script.folder().install(this);
        }
        void execute(Runnable action){execute(action, true);}
        boolean acceptsPluginTask(Cpu currentCpu) {
            return cpu == currentCpu && !stateRestored && !stopRequested;
        }
        void requireOutsideTransform() {
            if (transformCallback) throw new LuaError("this operation must run outside a plugin data callback");
        }

        void transform(Runnable action) {
            budget.begin(Budget.TRANSFORM);
            prints = ioCalls = 0;
            transformCallback = true;
            try {
                action.run();
                budget.verify();
            } catch (ScriptAbort failure) {
                if (!stopRequested) {
                    error(this, failure.getMessage());
                    pluginFailure = "execution limit reached";
                }
                stopRequested = true;
            } catch (RuntimeException | StackOverflowError failure) {
                error(this, "plugin callback: " + LuaDiagnostics.failure(failure));
                pluginFailure = "script error";
                stopRequested = true;
            } finally {
                transformCallback = false;
            }
        }

        boolean acceptTransformResult() {
            budget.verify();
            return !stopRequested;
        }
        void runInstruction(InstructionHook hook) {
            execute(() -> {
                instructionCallback = true;
                try {
                    LuaValue value = hook.callback().call();
                    if (hook.outputRegister() != 0 && !value.isnil() && !stopRequested) {
                        int replacement = CorruptorHooks.word(LuaApi.integer(value));
                        budget.verify();
                        cpu.GPR[hook.outputRegister()] = replacement;
                    }
                } finally {
                    instructionCallback = false;
                }
            }, false);
        }
        void execute(Runnable action, boolean publishOverlay){
            execute(action, publishOverlay, Budget.DEFAULT);
        }
        void execute(Runnable action, boolean publishOverlay, Budget.Limit limit){
            budget.begin(limit);prints=ioCalls=0;
            if(publishOverlay)overlay.begin();
            try{action.run();budget.verify();if(stopRequested)finish(this,"stopped");else if(publishOverlay)overlay.publish();}
            catch(ScriptAbort failure){if(!stopRequested)error(this,failure.getMessage());finish(this,stopRequested?"stopped":"execution limit reached");}
            catch(RuntimeException|StackOverflowError failure){error(this,"script error: "+LuaDiagnostics.failure(failure));finish(this,"script error");}
        }
    }
    static final class Budget extends DebugLib {
        record Limit(int instructions, int millis) {}
        static final Limit DEFAULT = new Limit(100_000, 150);
        static final Limit FRAME = new Limit(8_000_000, 500);
        static final Limit TRANSFORM = new Limit(2_000_000, 100);
        Session session;int remaining;long deadline;
        private Limit limit;
        Budget(Session session){this.session=session;}
        void begin(Limit limit){
            this.limit=limit;
            remaining=limit.instructions();
            deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(limit.millis());
        }
        void verify(){
            if(remaining<0)throw limitError("lua callback exceeded its instruction limit");
            if(System.nanoTime()>deadline)throw limitError("lua callback exceeded its "+limit.millis()+" ms deadline");
        }
        private ScriptAbort limitError(String message) {
            return new ScriptAbort(message + "\n" + traceback(1));
        }
        void hostIo(Runnable action){
            session.requireOutsideTransform();
            if(session.instructionCallback)throw new LuaError("state operations must run outside an instruction callback");
            if(session.pluginCallback)throw new LuaError("state operations must run outside a plugin task callback");
            if(++session.ioCalls>2)throw new LuaError("at most two state operations per callback");
            long before=System.nanoTime();try{action.run();}finally{deadline+=System.nanoTime()-before;}
        }
        @Override public void onInstruction(int pc,Varargs values,int top){
            if(session != null && session.stopRequested)throw new ScriptAbort("script stop requested");
            super.onInstruction(pc,values,top);
            if(--remaining<0||(remaining&255)==0)verify();
        }
    }
    private LuaScripts(){}
}
