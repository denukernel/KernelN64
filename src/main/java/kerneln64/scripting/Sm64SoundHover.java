package kerneln64.scripting;

import java.awt.Point;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Pattern;
import javax.swing.JTextArea;
import javax.swing.text.BadLocationException;
import kerneln64.Main;
import kerneln64.cheats.Sm64Compatibility;

/** Decodes packed sound arguments for the SM64 Lua editor. */
final class Sm64SoundHover {
    private static final int FIRST_VIRTUAL_SEGMENT = 0x80000000;
    private static final int BANK_AND_ID = 0xF0FF0000;
    private static final Pattern TOKEN = Pattern.compile("(?<![\\w.])(?:0[xX]|\\$)[0-9a-fA-F]{1,8}(?![\\w.])");
    private static final Pattern SOUND_CONTEXT = Pattern.compile(
        "(?is).*\\b(?:sound(?:_?(?:id|bits))?|sfx(?:_?id)?|sound_[a-z0-9_]+)\\s*=\\s*$"
        + "|(?is).*\\bplay_sound\\s*\\(\\s*$");
    private static final Pattern SOUND_COMMENT = Pattern.compile("^\\s*[,;]?\\s*--\\s*SOUND_[A-Z0-9_]+\\b");
    private static final String[] BANKS = {"action", "moving", "voice", "general", "environment", "object",
        "air", "menu", "general 2", "object 2"};
    private record Names(Map<Integer, String> exact, Map<Integer, String> byId) {}
    private static final Names NAMES = load();

    private Sm64SoundHover() {}

    static String tooltip(JTextArea editor, int packed, Point mouse) {
        if (Main.mem == null || !Sm64Compatibility.detect(Main.mem.rom).family()) return null;
        int offset = editor.viewToModel2D(mouse);
        if (offset < 0) return null;
        try {
            int row = editor.getLineOfOffset(offset);
            int start = editor.getLineStartOffset(row);
            String text = editor.getText(start, editor.getLineEndOffset(row) - start);
            return describe(packed, isSoundContext(text, offset - start));
        } catch (BadLocationException ignored) { return null; }
    }

    static boolean isSoundContext(String line, int offset) {
        var tokens = TOKEN.matcher(line);
        while (tokens.find()) {
            if (offset < tokens.start() || offset > tokens.end()) continue;
            return SOUND_CONTEXT.matcher(line.substring(0, tokens.start())).matches()
                || SOUND_COMMENT.matcher(line.substring(tokens.end())).find();
        }
        return false;
    }

    static String describe(int packed, boolean soundContext) {
        int bank = packed >>> 28;
        if (bank >= BANKS.length || (packed & 0xF) > 2 || (packed & 0x40) != 0) return null;
        boolean looksLikeAddress = Integer.compareUnsigned(packed, FIRST_VIRTUAL_SEGMENT) >= 0 || packed >= 0 && packed < 0x800000;
        if (looksLikeAddress && !soundContext) return null;
        String name = NAMES.exact.get(packed & ~0xF);
        if (name == null) name = NAMES.byId.get(packed & BANK_AND_ID);
        if (name == null && (!soundContext || looksLikeAddress)) return null;
        if (name == null) name = "unknown sound";
        List<String> flags = new ArrayList<>();
        if ((packed & 0x80) != 0) flags.add("discrete playback");
        if ((packed & 0x08000000) != 0) flags.add("fixed pitch");
        if ((packed & 0x01000000) != 0) flags.add("no distance volume loss");
        if ((packed & 0x02000000) != 0) flags.add("vibrato");
        if ((packed & 0x04000000) != 0) flags.add("no distance priority loss");
        if ((packed & 0x20) != 0) flags.add("no echo");
        if ((packed & 0x10) != 0) flags.add("lowers music volume");
        String attributes = flags.isEmpty() ? "" : " • " + String.join(", ", flags);
        return String.format(Locale.ROOT, "%08X  %s • SM64 %s bank, ID 0x%02X, priority 0x%02X%s",
            packed, name, BANKS[bank], (packed >>> 16) & 0xFF, (packed >>> 8) & 0xFF, attributes);
    }

    private static Names load() {
        var exact = new HashMap<Integer, String>();
        var families = new HashMap<Integer, TreeSet<String>>();
        try (var source = Sm64SoundHover.class.getResourceAsStream("sm64-sounds.properties")) {
            if (source != null) {
                var properties = new Properties();
                properties.load(source);
                for (String key : properties.stringPropertyNames()) {
                    int value = Integer.parseUnsignedInt(key, 16);
                    String names = properties.getProperty(key);
                    exact.put(value, names.replace("; ", " / "));
                    var aliases = families.computeIfAbsent(value & BANK_AND_ID, unused -> new TreeSet<>());
                    aliases.addAll(List.of(names.split("; ")));
                }
            }
        } catch (IOException | IllegalArgumentException error) {
            System.err.println("Could not load SM64 sound names: " + error.getMessage());
        }
        var byId = new HashMap<Integer, String>();
        families.forEach((key, names) -> byId.put(key, String.join(" / ", names)));
        return new Names(Map.copyOf(exact), Map.copyOf(byId));
    }
}
