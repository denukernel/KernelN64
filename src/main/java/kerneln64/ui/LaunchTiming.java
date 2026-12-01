package kerneln64.ui;

/** Optional timings for ROM startup, switching, and restarting. */
public final class LaunchTiming {
    private static final boolean enabled = Boolean.getBoolean("kerneln64.launchTiming");
    private static boolean presented;
    private LaunchTiming() {}
    static long begin() {
        return enabled ? System.nanoTime() : 0;
    }
    static void phase(long start, String name) {
        if (enabled) System.out.printf("Launch timing: %s after %.1f ms%n",
                name, (System.nanoTime() - start) / 1_000_000.0);
    }
    static void started(long start) {
        if (enabled) {
            presented = false;
            System.out.println("Launch timing: CPU started " + System.currentTimeMillis());
            phase(start, "CPU start");
        }
    }
    public static void firstFrame() {
        if (enabled && !presented) {
            presented = true;
            System.out.println("Launch timing: first frame " + System.currentTimeMillis());
        }
    }
}
