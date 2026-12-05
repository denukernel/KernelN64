package kerneln64.debugger;

import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import kerneln64.Main;
import kerneln64.cheats.Sm64Compatibility;
import kerneln64.cpu.Cop0;
import kerneln64.cpu.Cpu;

/** Samples at guest CPU boundaries and reports a stalled host from a separate thread. */
public final class KernelProgressWatch {
    private static final long STALL = TimeUnit.SECONDS.toNanos(8);
    private static final long SAMPLE = TimeUnit.MILLISECONDS.toNanos(100);
    private record Sample(long time, int pc, int frame, long graphics, int status, int cause, int epc) {}
    private record ExceptionSample(int pc, int cause, int bad, int frame) {}
    enum Stall { CPU_BOUNDARY, VIDEO_INTERRUPT, GRAPHICS_TASK }
    private volatile Sample sample;
    private volatile ExceptionSample lastException, lastTlb;
    private volatile String report = "";
    private volatile String threads = "";
    private long nextSample;

    public void boundary(Cpu cpu) {
        long now = System.nanoTime();
        if (now - nextSample < 0) return;
        nextSample = now + SAMPLE;
        int[] cp0 = cpu.cop0.CP0;
        sample = new Sample(now, cpu.pc, Main.video.currentFrame, Main.rsp.completedGraphicsTasks(),
            cp0[Cop0.STATUS_REGISTER], cp0[Cop0.CAUSE_REGISTER], cp0[Cop0.EPC_REGISTER]);
    }

    public void exception(int pc, int cause, int bad) {
        int code = (cause >>> 2) & 31;
        boolean tlb = code >= 1 && code <= 3;
        ExceptionSample previous = tlb ? lastTlb : lastException;
        int frame = Main.video.currentFrame;
        if (previous != null && previous.pc == pc && previous.cause == cause && previous.bad == bad
                && previous.frame == frame) return;
        var capture = new ExceptionSample(pc, cause, bad, frame);
        if (tlb) lastTlb = capture;
        else lastException = capture;
    }

    public String report() { return report; }
    String schedulerSummary() { return threads; }

    void scheduler(KernelThreadReader.Scheduler scheduler, boolean sm64) {
        if (scheduler == null) {
            threads = "No validated scheduler at the last monitor sample.\n";
            return;
        }
        StringBuilder description = new StringBuilder(scheduler.partial()
            ? "Last guest snapshot (fault contexts only):\n" : "Last guest scheduler snapshot:\n");
        for (var thread : scheduler.threads()) {
            description.append(String.format(Locale.ROOT, "  Thread %d (%s) @%08X %s PC %08X flags %04X %s%n",
                thread.id(), KernelThreadReader.name(thread.id(), sm64), thread.address(),
                scheduler.running() == thread.address() ? "CURRENT" : KernelThreadReader.state(thread.state()),
                thread.pc(), thread.flags(), thread.queue()));
        }
        threads = description.toString();
    }

    public String exceptionSummary(String hash) {
        KernelRomMap map = KernelRomMap.current(hash);
        return describe("Last synchronous guest exception", lastException, map)
            + describe("Last guest TLB exception (may be handled by the game)", lastTlb, map);
    }

    private static String describe(String label, ExceptionSample exception, KernelRomMap map) {
        if (exception == null) return "";
        String pc = map == null ? String.format(Locale.ROOT, "%08X", exception.pc) : map.format(exception.pc);
        int code = (exception.cause >>> 2) & 31;
        String bad = code >= 1 && code <= 5 ? String.format(Locale.ROOT, " BadVAddr %08X.", exception.bad) : "";
        return String.format(Locale.ROOT, "%s at VI %d, PC %s, Cause %08X (%s).%s%n",
            label, exception.frame, pc, exception.cause, KernelThreadFault.explanation(code), bad);
    }

    public void start(Cpu cpu, Thread cpuThread) {
        String hash = Main.currentRomHash;
        String rom = Main.currentRomFile == null ? "(unknown)" : Main.currentRomFile.getName();
        boolean watchGraphics = Sm64Compatibility.detect(Main.mem.rom).family();
        Thread worker = new Thread(() -> monitor(cpu, cpuThread, hash, rom, watchGraphics), "KernelN64 progress watchdog");
        worker.setDaemon(true);
        worker.start();
    }

    static Stall classify(long cpuAge, long viAge, long graphicsAge, boolean watchGraphics, boolean paused) {
        if (paused) return null;
        if (cpuAge >= STALL) return Stall.CPU_BOUNDARY;
        if (viAge >= STALL) return Stall.VIDEO_INTERRUPT;
        if (watchGraphics && graphicsAge >= STALL) return Stall.GRAPHICS_TASK;
        return null;
    }

    private void monitor(Cpu cpu, Thread cpuThread, String hash, String rom, boolean watchGraphics) {
        long lastFrameAt = System.nanoTime(), lastGraphicsAt = lastFrameAt, started = lastFrameAt;
        int frame = 0;
        long graphics = 0;
        Stall reported = null;
        while (cpu.running && cpuThread.isAlive()) {
            try { Thread.sleep(500); }
            catch (InterruptedException stop) { return; }
            if (!cpu.running || !cpuThread.isAlive()) return;
            Sample current = sample;
            long now = System.nanoTime();
            boolean paused = cpu.isPaused();
            if (current != null) {
                if (current.frame != frame) {
                    if (current.frame < frame) lastGraphicsAt = now; // A state was restored.
                    frame = current.frame;
                    lastFrameAt = now;
                }
                if (current.graphics != graphics) {
                    graphics = current.graphics;
                    lastGraphicsAt = now;
                }
            }
            if (paused) lastFrameAt = lastGraphicsAt = now;
            long cpuAge = now - (current == null ? started : current.time), viAge = now - lastFrameAt;
            long graphicsAge = now - lastGraphicsAt;
            Stall stall = classify(cpuAge, viAge, graphicsAge, watchGraphics, paused);
            if (stall != null && stall != reported) {
                String reason = switch (stall) {
                    case CPU_BOUNDARY -> "CPU stopped reaching instruction boundaries";
                    case VIDEO_INTERRUPT -> "CPU still active but video interrupts stopped advancing";
                    case GRAPHICS_TASK -> "CPU and video interrupts still active but SM64 graphics tasks stopped completing";
                };
                String header = "SUSPECTED STALL: " + reason + ".";
                StringBuilder details = new StringBuilder(header).append('\n');
                details.append(String.format(Locale.ROOT, "Seconds since progress: CPU %.1f, VI %.1f, graphics %.1f%n",
                    cpuAge / 1e9, viAge / 1e9, graphicsAge / 1e9));
                if (current != null) {
                    KernelRomMap map = KernelRomMap.current(hash);
                    String pc = map == null ? String.format(Locale.ROOT, "%08X", current.pc) : map.format(current.pc);
                    details.append(String.format(Locale.ROOT, "Last CPU sample: PC %s | VI %d | graphics tasks %d%n"
                        + "CP0 Status %08X Cause %08X EPC %08X%n", pc, current.frame, current.graphics,
                        current.status, current.cause, current.epc));
                }
                details.append(exceptionSummary(hash)).append(threads);
                KernelThreadMonitor monitor = KernelThreadMonitor.active;
                if (monitor != null && monitor.cpu == cpu) details.append(monitor.crashEvidence());
                if (stall == Stall.CPU_BOUNDARY) {
                    details.append("Host CPU thread state: ").append(cpuThread.getState()).append('\n');
                    for (StackTraceElement item : cpuThread.getStackTrace()) details.append("    at ").append(item).append('\n');
                }
                try {
                    Path file = CrashDiagnostics.writeStall(rom, hash, details.toString());
                    report = header + "\nReport: " + file.toAbsolutePath();
                } catch (java.io.IOException error) {
                    report = header + "\nCould not write report: " + error.getMessage();
                }
                System.err.println(report);
            }
            reported = stall;
        }
    }
}
