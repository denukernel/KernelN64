package kerneln64.ui;

import kerneln64.Main;

import java.util.Properties;

/** Host pacing preference; guest clocks and savestates do not contain this setting. */
public final class FastForwardOptions {
    static final int MIN_VI = 120, MAX_VI = 1200;
    private static final int DEFAULT_VI = 400;
    private static final int LEGACY_DEFAULT_VI = 120;
    private static final String TARGET_KEY = "fastForward.targetVi";
    private static final String LEGACY_TARGET_KEY = "fastForward.vi";
    private static volatile int targetVi = DEFAULT_VI;
    public static int targetVi(){return targetVi;}
    public static float multiplier(){return targetVi/60.0f;}
    public static void setTargetVi(int value){
        if(value<MIN_VI || value>MAX_VI)throw new IllegalArgumentException("Choose 120–1200 VI/s.");
        targetVi=value;
        if(Main.isFastForward && !Main.shiftHeld)Main.setFastForward(true);
    }
    public static void load(Properties config) {
        String target = config.getProperty(TARGET_KEY);
        boolean legacy = target == null;
        if (legacy) target = config.getProperty(LEGACY_TARGET_KEY);

        int value = DEFAULT_VI;
        if (target != null) {
            try {
                value = Integer.parseInt(target);
            } catch (NumberFormatException ignored) {
                // Use the default for invalid settings.
            }
        }
        // Older releases saved 120 even when the user never chose a target.
        if ((legacy && value == LEGACY_DEFAULT_VI) || value < MIN_VI || value > MAX_VI) {
            value = DEFAULT_VI;
        }
        targetVi = value;
    }

    public static void save(Properties config) {
        config.setProperty(TARGET_KEY, Integer.toString(targetVi));
        config.remove(LEGACY_TARGET_KEY);
    }
}
