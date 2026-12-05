package kerneln64.debugger;
import java.nio.ByteBuffer;
import java.util.*;

/** Read-only libultra OSThread/OSMesgQueue decoding. All calls run on the CPU thread. */
public final class KernelThreadReader {
    public record ThreadInfo(int address, int id, int priority, int state, int flags, int pc, int sp, String queue) {}
    public record Scheduler(int address, int running, int faulted, List<ThreadInfo> threads, boolean partial) {
        public Scheduler(int address, int running, int faulted, List<ThreadInfo> threads) {
            this(address, running, faulted, threads, false);
        }
    }
    static int physical(ByteBuffer ram, int address, int length) {
        if ((address & 0xE0000000) != 0x80000000 && (address & 0xE0000000) != 0xA0000000) return -1;
        int p = address & 0x1FFFFFFF;
        return (address & 3) == 0 && length >= 0 && p <= ram.capacity() - length ? p : -1;
    }
    public static Scheduler discover(ByteBuffer ram, boolean sm64) {
        Scheduler found = null, early = null;
        boolean ambiguousEarly = false;
        for (int p = 0; p <= ram.capacity() - 24; p += 4) {
            if (ram.getInt(p) != 0 || ram.getInt(p + 4) != -1) continue;
            Scheduler candidate = read(ram, p | 0x80000000);
            if (candidate == null) continue;
            Set<Integer> ids = new HashSet<>();
            for (ThreadInfo t : candidate.threads()) ids.add(t.id());
            if (candidate.threads().size() >= 3 && (!sm64 || ids.containsAll(Set.of(1, 3, 4, 5)))) {
                if (found != null) return null;
                found = candidate;
                continue;
            }
            // During boot there may be just the idle thread or an early faulted thread.
            // Require the runnable queue head to agree with the active list as well.
            int runQueue = ram.getInt(p + 8);
            if (runQueue != candidate.address()
                    && candidate.threads().stream().noneMatch(thread -> thread.address() == runQueue)) continue;
            if (candidate.running() == 0 && candidate.faulted() == 0
                    && candidate.threads().stream().noneMatch(thread -> (thread.flags() & 2) != 0)) continue;
            if (early != null) ambiguousEarly = true;
            early = candidate;
        }
        return found != null ? found : ambiguousEarly ? null : early;
    }
    static Scheduler read(ByteBuffer ram, int address) {
        int p = physical(ram, address, 24);
        if (p < 0 || ram.getInt(p) != 0 || ram.getInt(p + 4) != -1) return null;
        int running = ram.getInt(p + 16), faulted = ram.getInt(p + 20), next = ram.getInt(p + 12);
        List<ThreadInfo> threads = new ArrayList<>(); Set<Integer> visited = new HashSet<>();
        while (next != address) {
            if (threads.size() >= 64 || !visited.add(next)) return null;
            ThreadInfo thread = context(ram, next, next == faulted);
            if (thread == null) return null;
            threads.add(thread);
            int t = physical(ram, next, 0x1B0);
            next = ram.getInt(t + 12);
        }
        if (threads.isEmpty() || (running != 0 && !visited.contains(running))
                || (faulted != 0 && !visited.contains(faulted))) return null;
        threads.sort(Comparator.comparingInt(ThreadInfo::id).thenComparingInt(ThreadInfo::priority));
        return new Scheduler(address, running, faulted, List.copyOf(threads));
    }

    static Scheduler recoverFaults(ByteBuffer ram, Scheduler previous) {
        int p = physical(ram, previous.address(), 24);
        if (p < 0 || ram.getInt(p) != 0 || ram.getInt(p + 4) != -1) return null;
        int faulted = ram.getInt(p + 20);
        Map<Integer, ThreadInfo> recovered = new LinkedHashMap<>();
        ThreadInfo pointed = context(ram, faulted, true);
        if (pointed != null && pointed.state() == 1) {
            int context = physical(ram, faulted, 0x1B0);
            int exceptionCode = (ram.getInt(context + 0x120) >>> 2) & 31;
            if (exceptionCode != 0 || (pointed.flags() & 2) != 0) recovered.put(faulted, pointed);
        }
        for (ThreadInfo old : previous.threads()) {
            ThreadInfo current = context(ram, old.address(), old.address() == faulted);
            if (current != null && current.id() == old.id() && (current.flags() & 2) != 0)
                recovered.putIfAbsent(current.address(), current);
        }
        if (recovered.isEmpty()) return null;
        return new Scheduler(previous.address(), 0, recovered.containsKey(faulted) ? faulted : 0,
            List.copyOf(recovered.values()), true);
    }

    private static ThreadInfo context(ByteBuffer ram, int address, boolean pointed) {
        int t = physical(ram, address, 0x1B0);
        if (t < 0) return null;
        int priority = ram.getInt(t + 4), state = ram.getShort(t + 0x10) & 65535;
        int flags = ram.getShort(t + 0x12) & 65535, id = ram.getInt(t + 0x14), fp = ram.getInt(t + 0x18);
        int pc = ram.getInt(t + 0x11C), sp = ram.getInt(t + 0xF4);
        if (priority < 0 || priority > 255 || id < 0 || id > 65535 || fp < 0 || fp > 1
                || (state != 1 && state != 2 && state != 4 && state != 8)
                || (!pointed && (flags & 2) == 0 && (physical(ram, pc, 4) < 0 || physical(ram, sp, 0) < 0))) return null;
        return new ThreadInfo(address, id, priority, state, flags, pc, sp,
            state == 8 ? queue(ram, ram.getInt(t + 8), address) : "—");
    }
    private static String queue(ByteBuffer ram, int pointer, int thread) {
        // OSThread.queue points to either OSMesgQueue.mtqueue or .fullqueue.
        for (int offset : new int[]{0, 4}) {
            int address = pointer - offset, q = physical(ram, address, 24);
            if (q < 0) continue;
            int count = ram.getInt(q + 8), first = ram.getInt(q + 12), capacity = ram.getInt(q + 16);
            if (capacity < 1 || capacity > 4096 || count < 0 || count > capacity || first < 0 || first >= capacity
                    || physical(ram, ram.getInt(q + 20), capacity * 4) < 0) continue;
            int link = ram.getInt(q + offset); boolean member = false;
            for (int i = 0; i < 64; i++) {
                if (link == thread) { member = true; break; }
                int l = physical(ram, link, 8);
                if (l < 0 || ram.getInt(l + 4) == -1) break;
                link = ram.getInt(l);
            }
            if (member) return String.format(Locale.ROOT, "%s %d/%d @%08X", offset == 0 ? "RECV" : "SEND", count, capacity, address);
        }
        return String.format("Queue unknown @%08X", pointer);
    }
    static String name(int id, boolean sm64) {
        if (!sm64) return "Guest thread";
        return switch (id) { case 0 -> "SYSTEM WORKER"; case 1 -> "IDLE LOOP"; case 2 -> "FAULT HANDLER"; case 3 -> "MASTER SCHED";
            case 4 -> "SOUND DRIVER"; case 5 -> "MAIN GAME LOOP"; default -> "OS / OTHER"; };
    }
    static String state(int state) {
        return switch (state) { case 1 -> "STOPPED"; case 2 -> "RUNNABLE"; case 4 -> "RUNNING"; case 8 -> "WAITING"; default -> "UNKNOWN"; };
    }
}

