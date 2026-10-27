package kerneln64.ui;

/** Optional timestamps for measuring external startup without a test launcher. */
public final class LaunchTiming {
    private static final boolean enabled = Boolean.getBoolean("kerneln64.launchTiming");
    private static boolean presented;
    private LaunchTiming() {}
    public static void started() {
        if (enabled) System.out.println("Launch timing: CPU started " + System.currentTimeMillis());
    }
    public static void firstFrame() {
        if (enabled && !presented) {
            presented = true;
            System.out.println("Launch timing: first frame " + System.currentTimeMillis());
        }
    }
}
