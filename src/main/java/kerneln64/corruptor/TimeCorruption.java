package kerneln64.corruptor;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import kerneln64.Main;
import kerneln64.ui.RomLifecycle;

/** One deterministic recipe for both the live preview and the exported script. */
public record TimeCorruption(String romHash, int seed, int intensity, Set<Effect> effects, int version,
                             AsmDomain asmDomain, AsmMode asmMode, SoundMode soundMode) {
    public static final String SM64_US_EXTENDED = "5cd3a174dede8bd9dc1cac671a7a5459600db1dc6d2c556a09de11f1374bc5a0";
    public static final int VMD_VERSION = 6;
    public static final int VMD_SCAN_VERSION = 7;
    public static final int ASM_MODE_VERSION = 8;
    public static final int EXPANDED_NOP_VERSION = 9;
    public static final int SCENE_NOP_VERSION = 10;
    public static final int SCENE_ASM_VERSION = 11;
    public static final int COMBINED_NOP_VERSION = 12;
    public static final int SOUND_SEQUENCER_VERSION = 13;
    public static final int SOUND_EVENTS_VERSION = 14;
    public static final int UNCANNY_AUDIO_VERSION = 15;
    public static final int AUDIO_DRIVER_VERSION = 16;
    public static final int AMBIENT_AUDIO_VERSION = 17;
    public static final int AMBIENT_SWAP_VERSION = 18;
    public static final int CURRENT_VERSION = AMBIENT_SWAP_VERSION;

    public enum AsmDomain {
        ALL("All Three"), PART_1("Part 1 · Goddard"), PART_2("Part 2 · Game"), PART_3("Part 3 · Engine");

        private final String label;

        AsmDomain(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public enum AsmMode {
        RANDOM("Random operands"), NOP("NOP");

        private final String label;

        AsmMode(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }

    public enum SoundMode {
        NOTE_SCRAMBLE("Note Scramble", "PITCH_DRIFT"),
        BROKEN_PHRASES("Broken Phrases", "TEMPO_SWING"),
        TRACK_SWAP("Track Swap", "RHYTHM_GATE"),
        ALIEN_MIX("Alien Mix", "REMIX");

        private final String label;
        private final String legacyName;

        SoundMode(String label, String legacyName) {
            this.label = label;
            this.legacyName = legacyName;
        }

        String storedName(int version) {
            return version < SOUND_EVENTS_VERSION ? legacyName : name();
        }

        static SoundMode readName(String name, int version) {
            if (version >= SOUND_EVENTS_VERSION) return valueOf(name);
            for (SoundMode mode : values()) {
                if (mode.legacyName.equals(name)) return mode;
            }
            throw new IllegalArgumentException("Unknown legacy sound mode.");
        }

        @Override public String toString() { return label; }
    }

    public enum Effect {
        GODDARD("Goddard mesh"), MUSIC("Music"), TEXT("Dialog and letters"), TEXTURES("Texture shuffle"),
        SFX("Sound effects"), ASM("ASM (RDRAM instructions)"), LOGIC("Movement logic"),
        SOUND_SEQUENCER("Sound Sequencer"), BIRDS("bird sounds"), AMBIENT("ambient sounds"),
        BIRD_SWAP("swap bird sounds"), AMBIENT_SWAP("swap ambient sounds");

        public final String label;

        Effect(String label) { this.label = label; }

        public boolean needsSm64() { return this != TEXTURES; }

        private int firstVersion() {
            return switch (this) {
                case SOUND_SEQUENCER -> SOUND_SEQUENCER_VERSION;
                case BIRDS, AMBIENT -> AMBIENT_AUDIO_VERSION;
                case BIRD_SWAP, AMBIENT_SWAP -> AMBIENT_SWAP_VERSION;
                default -> 1;
            };
        }
    }

    public TimeCorruption(String romHash, int seed, int intensity, Set<Effect> effects) {
        this(romHash, seed, intensity, effects, CURRENT_VERSION, AsmDomain.ALL);
    }

    public TimeCorruption(String romHash, int seed, int intensity, Set<Effect> effects, int version) {
        this(romHash, seed, intensity, effects, version, AsmDomain.ALL);
    }

    public TimeCorruption(String romHash, int seed, int intensity, Set<Effect> effects, int version, AsmDomain asmDomain) {
        this(romHash, seed, intensity, effects, version, asmDomain, AsmMode.RANDOM);
    }

    public TimeCorruption(String romHash, int seed, int intensity, Set<Effect> effects, int version,
                          AsmDomain asmDomain, AsmMode asmMode) {
        this(romHash, seed, intensity, effects, version, asmDomain, asmMode, SoundMode.NOTE_SCRAMBLE);
    }

    public TimeCorruption {
        if (!Objects.requireNonNull(romHash).matches("[a-f0-9]{64}"))
            throw new IllegalArgumentException("Invalid ROM fingerprint.");
        if (intensity < 1 || intensity > 100) throw new IllegalArgumentException("Intensity must be 1–100.");
        effects = Set.copyOf(effects);
        if (effects.isEmpty()) throw new IllegalArgumentException("Select at least one effect.");
        if (version < 1 || version > CURRENT_VERSION) throw new IllegalArgumentException("Unsupported recipe version.");
        asmDomain = Objects.requireNonNull(asmDomain);
        if (version < VMD_VERSION && asmDomain != AsmDomain.ALL)
            throw new IllegalArgumentException("This recipe version has no selectable ASM domain.");
        asmMode = Objects.requireNonNull(asmMode);
        if (asmMode != AsmMode.RANDOM && (version < ASM_MODE_VERSION || !effects.contains(Effect.ASM)))
            throw new IllegalArgumentException("NOP mode requires a current ASM recipe.");
        soundMode = Objects.requireNonNull(soundMode);
        if (version < SOUND_SEQUENCER_VERSION && effects.contains(Effect.SOUND_SEQUENCER)
                || soundMode != SoundMode.NOTE_SCRAMBLE && !effects.contains(Effect.SOUND_SEQUENCER))
            throw new IllegalArgumentException("Choose Sound Sequencer to use a sound mode.");
        if (effects.stream().anyMatch(effect -> version < effect.firstVersion()))
            throw new IllegalArgumentException("The selected effects require a newer recipe version.");
        if (!supportsSm64(romHash) && effects.stream().anyMatch(effect ->
                effect.needsSm64() && (version != 1 || effect != Effect.TEXT)
                && (version < AUDIO_DRIVER_VERSION || effect != Effect.SOUND_SEQUENCER)))
            throw new IllegalArgumentException("These game-specific effects require the supported SM64 US extended ROM.");
    }

    public static boolean supportsSm64(String romHash) { return SM64_US_EXTENDED.equals(romHash); }

    public static String activeRecipeHash() {
        String original = RomLifecycle.originalRomHash();
        return original == null ? Main.currentRomHash : original;
    }

    public boolean needsOpenGl() { return effects.contains(Effect.TEXTURES) || version == 1 && effects.contains(Effect.TEXT); }

    public String luaSource() {
        StringBuilder source = new StringBuilder("""
                -- kernel time corruptor
                -- load the same baseline savestate for the same starting point.
                -- change these settings before running the script.
                local seed = """).append(' ').append(seed).append("\nlocal intensity = ").append(intensity)
                .append("\nlocal effects = {\n");
        for (Effect effect : Effect.values()) {
            if (version < effect.firstVersion()) continue;
            source.append("    ").append(effect.name().toLowerCase(Locale.ROOT)).append(" = ")
                    .append(effects.contains(effect)).append(",\n");
        }
        source.append("}\nlocal rom_hash = \"").append(romHash).append("\"\n");
        source.append("assert(emu.romhash() == rom_hash or (emu.rombasehash and emu.rombasehash() == rom_hash), "
                + "\"this corruption belongs to a different rom\")\n");
        if (version >= VMD_VERSION) source.append("-- asm domain: 0 = all, 1 = goddard, 2 = game, 3 = engine\n")
                .append("local asm_domain = ").append(asmDomain.ordinal()).append('\n');
        if (version >= ASM_MODE_VERSION) source.append("local asm_nop = ").append(asmMode == AsmMode.NOP).append('\n');
        if (version >= SOUND_SEQUENCER_VERSION)
            source.append("local sound_mode = \"").append(soundMode.storedName(version).toLowerCase(Locale.ROOT)).append("\"\n");
        return source.append(version == 1 ? LEGACY_LUA : TimeCorruptionEffects.lua(version)).toString();
    }

    private static final String LEGACY_LUA = """

            assert(seed == math.floor(seed) and seed >= -2147483648 and seed <= 2147483647,
                "seed must fit a signed 32-bit integer")
            assert(intensity == math.floor(intensity) and intensity >= 1 and intensity <= 100,
                "intensity must be an integer from 1 to 100")
            local is_sm64 = rom_hash == "%s"
            assert(is_sm64 or not (effects.goddard or effects.music or effects.sfx or effects.asm or effects.logic),
                "these game-specific effects require the supported sm64 us extended rom")

            local amount = intensity / 100
            local function variation(key)
                local value = bit32.bxor(seed, key * 65537)
                value = bit32.bxor(value, bit32.lshift(value, 13))
                value = bit32.bxor(value, bit32.rshift(value, 17))
                value = bit32.bxor(value, bit32.lshift(value, 5))
                return value / 4294967295
            end

            if effects.text then corruptor.set("font", seed, intensity) end
            if effects.textures then
                corruptor.set("texture", seed, intensity)
                corruptor.set("tile_shift", seed, intensity)
            end
            if effects.sfx then
                local mode = variation(19) < 0.5 and "mario_boing" or "mario_cannon"
                corruptor.set(mode, seed, intensity)
            end

            -- change music-player tempo while leaving the sfx player independent.
            local tick = 0
            local goddard_patches = {}
            if effects.music then
                event.onsm64("audio_mix", function()
                    local mix = math.floor(tick / 32)
                    tick = tick + 1
                    for index = 0, 1 do
                        local player = 0x80222618 + index * 0x140
                        if bit32.band(memory.read_u8(player), 0x98) == 0x80 then
                            local tempo = 120 + (45 + variation(mix * 2 + index + 23) * 210 - 120) * amount
                            memory.patch_u16(player + 0x0a, math.floor(tempo * 48 + 0.5))
                        end
                    end
                end)
            end

            local goddard_sites = {0x8018e6fc, 0x8018e720, 0x8018e744}
            local function stretch_goddard()
                -- patch only the title-screen overlay's picked-joint spring constants.
                if memory.read_u32(0x8018e660) ~= 0x27bdff38
                    or memory.read_u32(0x8018e664) ~= 0xafbf0034
                    or memory.read_u32(0x8018e700) ~= 0x44819800 then return end
                for index, address in ipairs(goddard_sites) do
                    local word = memory.read_u32(address)
                    if word ~= goddard_patches[address] and bit32.rshift(word, 16) == 0x3c01 then
                        local high = bit32.band(word, 0xffff)
                        local sign = bit32.band(high, 0x8000)
                        local exponent = bit32.band(bit32.rshift(high, 7), 0xff)
                        if exponent > 0 and exponent < 255 then
                            local scale = 1 - amount * (0.55 + variation(index + 40) * 0.44)
                            local fraction = (1 + bit32.band(high, 0x7f) / 128) * scale
                            while fraction < 1 and exponent > 1 do
                                fraction, exponent = fraction * 2, exponent - 1
                            end
                            local immediate = sign + exponent * 128 + math.max(0, math.floor((fraction - 1) * 128))
                            goddard_patches[address] = 0x3c010000 + immediate
                            memory.patch_u16(address + 2, immediate)
                        end
                    end
                end
            end

            local function shift_jump_threshold()
                -- lui at, 0x41a0 loads 20.0f for the triple-jump forward speed check.
                if memory.read_u32(0x80253004) == 0x3c0141a0
                    and memory.read_u32(0x80253008) == 0x44815000
                    and memory.read_u32(0x8025300c) == 0xc5c80054 then
                    local spread = variation(61) < 0.5 and -256 or 160
                    local offset = math.max(1, math.floor(math.abs(spread) * amount)) * (spread < 0 and -1 or 1)
                    memory.patch_u32(0x80253004, 0x3c0141a0 + offset)
                end
            end

            local function twist_movement()
                local mario = memory.read_u32(0x8033b1f8)
                if mario < 0x80001000 or mario >= 0x80000000 + emu.ram_size() or mario %% 4 ~= 0 then return end
                local forward_speed = memory.read_original_float(0x8033b1c4)
                if math.abs(forward_speed) >= 1 and math.abs(forward_speed) <= 80 then
                    local gain = 1 + (variation(83) < 0.5 and -0.85 or 1.35) * amount
                    memory.patch_float(0x8033b1c4, math.max(-80, math.min(80, forward_speed * gain)))
                end
            end

            if effects.goddard or effects.asm or effects.logic then
                local function update()
                    if effects.goddard then stretch_goddard() end
                    if effects.asm then shift_jump_threshold() end
                    if effects.logic then twist_movement() end
                end
                update()
                event.onframe(update)
            end
            event.onloadstate(function()
                tick = 0
                goddard_patches = {}
            end)
            """.formatted(SM64_US_EXTENDED);
}
