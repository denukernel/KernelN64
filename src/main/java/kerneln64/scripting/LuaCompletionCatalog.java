package kerneln64.scripting;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import kerneln64.ui.ToolColors.Role;

/** Signatures for the libraries installed in LuaScripts and the Lua APIs exposed by this build. */
final class LuaCompletionCatalog {
    record Item(String name, String arguments) {
        String signature() { return name + "(" + arguments + ")"; }
    }

    record Context(int start, int end, String prefix) {}
    private static final String IDENTIFIER = "[A-Za-z_][A-Za-z_0-9]*";
    private static final String NAME = IDENTIFIER + "(?:[.:]" + IDENTIFIER + ")*";
    private static final Pattern CHAIN = Pattern.compile(NAME + "[.:]?");
    private static final Pattern DECLARATION = Pattern.compile("\\b(?:function\\s+(" + NAME + ")|(" + NAME
        + ")\\s*=\\s*function)\\s*\\(([\\w,\\.\\s]*)\\)");
    private static final Map<String, Item> STANDARD = standard();

    private LuaCompletionCatalog() {}

    static Map<String, Item> functions(String code, boolean modFolder) {
        var items = new TreeMap<>(STANDARD);
        if (!modFolder) items.keySet().removeIf(name -> name.startsWith("mod."));
        var declarations = DECLARATION.matcher(code);
        while (declarations.find()) {
            String name = declarations.group(1) == null ? declarations.group(2) : declarations.group(1);
            String arguments = declarations.group(3).strip().replaceAll("\\s*,\\s*", ", ");
            items.put(name, new Item(name, arguments));
        }
        return items;
    }

    static String mask(String text) {
        char[] code = text.toCharArray();
        for (var span : LuaSyntaxColors.spans(text)) {
            if (span.role() != Role.MUTED && span.role() != Role.STRING) continue;
            for (int i = span.start(); i < span.end(); i++)
                if (code[i] != '\n' && code[i] != '\r') code[i] = ' ';
        }
        return new String(code);
    }

    static boolean inCommentOrString(String text, int caret) {
        for (var span : LuaSyntaxColors.spans(text)) {
            if (span.start() >= caret) break;
            if (span.end() >= caret && (span.role() == Role.STRING || span.role() == Role.MUTED)) {
                if (span.end() > caret || span.role() == Role.MUTED) return true;
                char last = text.charAt(caret - 1);
                return last != '\'' && last != '"' && last != ']';
            }
        }
        return false;
    }

    static Context context(String text, int caret) {
        int start = caret;
        while (start > 0 && nameChar(text.charAt(start - 1))) start--;
        String prefix = text.substring(start, caret);
        if (!prefix.isEmpty() && !CHAIN.matcher(prefix).matches()) return null;
        int end = caret;
        while (end < text.length() && nameChar(text.charAt(end))) end++;
        return new Context(start, end, prefix);
    }

    static Item enclosingCall(String code, int caret, Map<String, Item> items) {
        var open = new ArrayDeque<Integer>();
        for (int i = 0; i < caret; i++) {
            char ch = code.charAt(i);
            if (ch == '(') open.push(i);
            else if (ch == ')' && !open.isEmpty()) open.pop();
        }
        for (int parenthesis : open) {
            int end = parenthesis;
            while (end > 0 && Character.isWhitespace(code.charAt(end - 1))) end--;
            int start = end;
            while (start > 0 && nameChar(code.charAt(start - 1))) start--;
            Item item = items.get(code.substring(start, end));
            if (item != null) return item;
        }
        return null;
    }

    static List<Item> matching(Map<String, Item> items, String prefix) {
        return items.values().stream().filter(item -> item.name.startsWith(prefix)).toList();
    }

    private static boolean nameChar(char ch) {
        return ch == '_' || ch == '.' || ch == ':' || Character.isLetterOrDigit(ch);
    }

    private static Map<String, Item> standard() {
        var items = new TreeMap<String, Item>();
        for (String signature : SIGNATURES.strip().split("\\R")) {
            int open = signature.indexOf('(');
            String name = signature.substring(0, open);
            items.put(name, new Item(name, signature.substring(open + 1, signature.length() - 1)));
        }
        for (int bits : new int[]{8, 16, 32}) {
            for (String prefix : List.of("memory.read_u", "memory.read_s")) {
                String name = prefix + bits;
                items.put(name, new Item(name, "address"));
            }
            for (String prefix : List.of("memory.write_u", "memory.patch_u")) {
                String name = prefix + bits;
                items.put(name, new Item(name, "address, value"));
            }
        }
        return Map.copyOf(items);
    }

    private static final String SIGNATURES = """
        mixin.onrom(function)
        mixin.onboot(function)
        rom.basehash()
        rom.size()
        rom.read(offset, count)
        rom.write(offset, bytes)
        rom.append(bytes [, alignment])
        assert(value [, message])
        error(message [, level])
        getmetatable(value)
        ipairs(table)
        next(table [, key])
        pairs(table)
        pcall(function, ...)
        print(...)
        rawequal(a, b)
        rawget(table, key)
        rawlen(value)
        rawset(table, key, value)
        select(index, ...)
        setmetatable(table, metatable)
        tonumber(value [, base])
        tostring(value)
        type(value)
        xpcall(function, handler, ...)
        math.abs(x)
        math.acos(x)
        math.asin(x)
        math.atan(x)
        math.atan2(y, x)
        math.ceil(x)
        math.cos(x)
        math.cosh(x)
        math.deg(radians)
        math.exp(x)
        math.floor(x)
        math.fmod(x, y)
        math.frexp(x)
        math.ldexp(mantissa, exponent)
        math.log(x [, base])
        math.max(x, ...)
        math.min(x, ...)
        math.modf(x)
        math.pow(x, y)
        math.rad(degrees)
        math.random([lower [, upper]])
        math.randomseed(seed)
        math.sin(x)
        math.sinh(x)
        math.sqrt(x)
        math.tan(x)
        math.tanh(x)
        string.byte(text [, start [, finish]])
        string.char(...)
        string.dump(function)
        string.find(text, pattern [, start [, plain]])
        string.format(format, ...)
        string.gmatch(text, pattern)
        string.gsub(text, pattern, replacement [, count])
        string.len(text)
        string.lower(text)
        string.match(text, pattern [, start])
        string.rep(text, count)
        string.reverse(text)
        string.sub(text, start [, finish])
        string.upper(text)
        table.concat(table [, separator [, start [, finish]]])
        table.insert(table [, position], value)
        table.pack(...)
        table.remove(table [, position])
        table.sort(table [, compare])
        table.unpack(table [, start [, finish]])
        bit32.arshift(value, shift)
        bit32.band(...)
        bit32.bnot(value)
        bit32.bor(...)
        bit32.btest(...)
        bit32.bxor(...)
        bit32.extract(value, field [, width])
        bit32.lrotate(value, shift)
        bit32.lshift(value, shift)
        bit32.replace(value, replacement, field [, width])
        bit32.rrotate(value, shift)
        bit32.rshift(value, shift)
        memory.read_float(address)
        memory.write_float(address, value)
        memory.read_original_float(address)
        memory.patch_float(address, value)
        memory.read_bytes(address, count)
        memory.watch(label, address, type [, callback])
        memory.unwatch(label)
        emu.getregister(name)
        emu.framecount()
        emu.ram_size()
        emu.romname()
        emu.romhash()
        emu.rombasehash()
        emu.pause()
        emu.resume()
        emu.stop()
        emu.set_frame_interpolation(enabled_or_nil)
        event.onframe(callback_or_nil)
        event.onloadstate(callback_or_nil)
        event.onstop(callback_or_nil)
        event.onsm64(stage, callback_or_nil)
        event.oninstruction(pc, word, callback_or_nil [, output_register])
        video.on_task(callback_or_nil)
        video.set_vertex_lighting(enabled_or_nil)
        video.set_hall_of_mirrors(enabled_or_nil)
        video.set_color(kind, rgb_or_nil)
        video.on_command(kind, callback_or_nil)
        video.set_display_list_mode(address, mode_or_nil)
        video.on_display_list(callback_or_nil)
        video.on_vertices(callback_or_nil)
        video.on_texture(callback_or_nil)
        video.invalidate_textures()
        audio.on_task(callback_or_nil)
        audio.on_command(kind, callback_or_nil)
        audio.on_samples(callback_or_nil)
        joypad.get([port])
        joypad.set(buttons [, port])
        joypad.clear([port])
        savestate.save(slot)
        savestate.load(slot)
        savestate.capture()
        savestate.restore(checkpoint)
        savestate.release(checkpoint)
        gui.text(x, y, text [, color])
        gui.line(x1, y1, x2, y2 [, color])
        gui.rect(x, y, width, height [, color])
        gui.clear()
        movie.record()
        movie.play()
        movie.stop()
        movie.status()
        movie.discard()
        mod.require(path)
        mod.read_bin(path)
        mod.patch_bin(address, path [, offset [, count]])
        mod.load_bin(address, path [, offset [, count]])
        corruptor.set(mode, seed [, coverage])
        corruptor.projection(options_or_nil [, seed])
        corruptor.clear()
        """;
}
