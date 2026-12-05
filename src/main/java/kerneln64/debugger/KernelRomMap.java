package kerneln64.debugger;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Locale;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Executable symbols from a GNU linker map, bound to a normalized cartridge hash. */
final class KernelRomMap {
    private static final String ADDRESS = "0x(?:00000000|ffffffff)?([89AaBb][0-9a-fA-F]{7})";
    private static final Pattern SECTION = Pattern.compile("\\s*\\.(text(?:\\.[^\\s]+)?)\\s+" + ADDRESS
        + "\\s+0x([0-9a-fA-F]+)\\s+(.+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern SYMBOL = Pattern.compile("\\s+" + ADDRESS + "\\s+([\\w.$@]+)\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern HASH = Pattern.compile("(?i)\\s*#\\s*rom-sha256\\s*[:=]\\s*([0-9a-f]{64})\\s*");
    private static volatile KernelRomMap attached;

    record Symbol(int start, int end, String name, String object) {}
    private record Section(int start, int end, String object) {}
    private final NavigableMap<Integer, Symbol> symbols;
    final String romHash;
    final String name;
    final String fingerprint;
    final boolean verified;

    private KernelRomMap(NavigableMap<Integer, Symbol> symbols, String romHash, String name, boolean verified, String fingerprint) {
        this.symbols = symbols;
        this.romHash = romHash;
        this.name = name;
        this.verified = verified;
        this.fingerprint = fingerprint;
    }

    static KernelRomMap current(String hash) {
        KernelRomMap map = attached;
        return map != null && map.romHash.equals(hash) ? map : null;
    }

    static void attach(KernelRomMap map) { attached = map; }

    static KernelRomMap read(Path file, String romHash) throws IOException {
        if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".map"))
            throw new IOException("Choose a .map file.");
        if (Files.size(file) > 32 * 1024 * 1024) throw new IOException("Linker map exceeds 32 MiB.");
        var symbols = new TreeMap<Integer, Symbol>();
        var block = new ArrayList<Symbol>();
        Section section = null;
        String wrapped = "";
        boolean verified = false;
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException error) { throw new IOException(error); }
        try (var inputStream = new DigestInputStream(Files.newInputStream(file), digest);
                var reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8.newDecoder()))) {
            for (String line; (line = reader.readLine()) != null;) {
                String trimmed = line.strip();
                var hash = HASH.matcher(line);
                if (hash.matches()) {
                    if (!hash.group(1).equalsIgnoreCase(romHash)) throw new IOException("Map ROM SHA-256 differs from the loaded ROM.");
                    verified = true;
                } else if (trimmed.toLowerCase(Locale.ROOT).startsWith("# rom-sha256")) {
                    throw new IOException("Invalid ROM SHA-256 in map.");
                }
                var input = SECTION.matcher(wrapped + line);
                wrapped = "";
                if (input.matches()) {
                    addBlock(symbols, block);
                    int start = address(input.group(2));
                    long size = parseSize(input.group(3));
                    section = size > 0 && size <= 0x800000L - start
                        ? new Section(start, start + (int) size, input.group(4).strip()) : null;
                } else if (trimmed.startsWith(".") || trimmed.startsWith("*") || trimmed.startsWith("LOAD ")) {
                    addBlock(symbols, block);
                    section = null;
                    if (trimmed.matches("\\.text(?:\\.[\\w.$]+)?")) wrapped = trimmed + " ";
                } else if (section != null) {
                    var symbol = SYMBOL.matcher(line);
                    if (symbol.matches()) {
                        int start = address(symbol.group(1));
                        if (start >= section.start && start < section.end && (start & 3) == 0)
                            block.add(new Symbol(start, section.end, symbol.group(2), section.object));
                    }
                }
            }
        }
        addBlock(symbols, block);
        if (symbols.isEmpty()) throw new IOException("Map has no supported GNU linker .text symbols in N64 RDRAM.");
        return new KernelRomMap(symbols, romHash, file.getFileName().toString(), verified,
            HexFormat.of().formatHex(digest.digest()));
    }

    private static long parseSize(String hex) {
        return hex.length() > 8 ? 0 : Long.parseLong(hex, 16);
    }

    private static void addBlock(TreeMap<Integer, Symbol> symbols, ArrayList<Symbol> block) {
        block.sort(java.util.Comparator.comparingInt(Symbol::start));
        int end = block.isEmpty() ? 0 : block.getLast().end;
        for (int i = block.size() - 1; i >= 0; i--) {
            Symbol s = block.get(i);
            if (s.start == end) continue;
            symbols.merge(s.start, new Symbol(s.start, end, s.name, s.object),
                (first, second) -> first.equals(second) ? first : new Symbol(first.start, first.start, "", ""));
            end = s.start;
        }
        block.clear();
    }

    private static int address(String hex) { return Integer.parseUnsignedInt(hex, 16) & 0x1FFFFFFF; }

    Symbol resolve(int pc) {
        if ((pc & 0xC0000003) != 0x80000000) return null;
        return resolveOffset(pc & 0x1FFFFFFF);
    }

    String describeAddress(int address) {
        int p = addressOffset(address);
        return format(address, resolveOffset(p), p);
    }

    Symbol addressSymbol(int address) { return resolveOffset(addressOffset(address)); }

    private static int addressOffset(int address) {
        return (address & 0xC0000000) == 0x80000000 ? address & 0x1FFFFFFF : address;
    }

    private Symbol resolveOffset(int p) {
        var entry = symbols.floorEntry(p);
        return entry != null && p < entry.getValue().end ? entry.getValue() : null;
    }

    String format(int pc) {
        return format(pc, resolve(pc), pc & 0x1FFFFFFF);
    }

    private static String format(int raw, Symbol symbol, int offset) {
        String address = String.format(Locale.ROOT, "%08X", raw);
        if (symbol == null) return address + " (unknown address)";
        return address + " " + symbol.name + "+0x" + Integer.toHexString(offset - symbol.start)
            + " [" + symbol.object + "]";
    }
}
