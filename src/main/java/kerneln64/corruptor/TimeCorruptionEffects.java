package kerneln64.corruptor;

/** Version 2 and newer recipes for the fingerprinted SM64 build. */
final class TimeCorruptionEffects {
    private TimeCorruptionEffects() {}

    static String lua(int version) {
        boolean sequencer = version >= TimeCorruption.SOUND_SEQUENCER_VERSION;
        boolean driver = version >= TimeCorruption.UNCANNY_AUDIO_VERSION;
        boolean ambient = version >= TimeCorruption.AMBIENT_AUDIO_VERSION;
        boolean ambientSwap = version >= TimeCorruption.AMBIENT_SWAP_VERSION;
        String audio = driver ? TimeCorruptionAudio.DRIVER_LUA
                : version >= TimeCorruption.SOUND_EVENTS_VERSION ? TimeCorruptionAudio.EVENT_LUA
                : sequencer ? TimeCorruptionAudio.LUA : "if effects.music then event.onsm64(\"audio_mix\", distort_music) end";
        if (ambient) audio += """
                if effects.birds then corruptor.set("sm64_bird_pitch", seed, intensity) end
                if effects.ambient then corruptor.set("sm64_ambient_pitch", seed, intensity) end
                """;
        if (ambientSwap) audio += """
                if effects.bird_swap then corruptor.set("sm64_bird_swap", seed, intensity) end
                if effects.ambient_swap then corruptor.set("sm64_ambient_swap", seed, intensity) end
                """;
        String soundGuard = sequencer && !driver ? " or effects.sound_sequencer" : "";
        if (ambient) soundGuard += " or effects.birds or effects.ambient";
        if (ambientSwap) soundGuard += " or effects.bird_swap or effects.ambient_swap";
        String body = LUA.replace("@SOUND_GUARD@", soundGuard)
                .replace("@DRIVER_STATE@", driver ? " or effects.sound_sequencer" : "")
                .replace("@AUDIO@", audio.stripTrailing())
                .replace("        @SOUND_RESET@\n", sequencer ? "        reset_sound_sequencer()\n" : "");
        if (version >= TimeCorruption.VMD_SCAN_VERSION)
            return body.replace("@ASM@", TimeCorruptionVmdScan.lua(version));
        if (version >= TimeCorruption.VMD_VERSION) return body.replace("@ASM@", TimeCorruptionVmd.LUA);
        String asm = version >= 3 ? TimeCorruptionAsm.BEHAVIOR_LUA : "local function apply_extra_asm() end";
        if (version >= 5) asm += "\n" + TimeCorruptionAsm.PROFILE_LUA;
        else if (version >= 3) {
            asm += "\n" + TimeCorruptionAsm.LEGACY_LUA;
            if (version == 4) asm += "\n" + TimeCorruptionAsm.SCENE_LUA;
        }
        return body.replace("@ASM@", asm);
    }

    private static final String LUA = """

            assert(seed == math.floor(seed) and seed >= -2147483648 and seed <= 2147483647,
                "seed must fit a signed 32-bit integer")
            assert(intensity == math.floor(intensity) and intensity >= 1 and intensity <= 100,
                "intensity must be an integer from 1 to 100")
            local sm64 = rom_hash == "@SM64@"
            assert(sm64 or not (effects.goddard or effects.music or effects.text or effects.sfx or effects.asm or effects.logic@SOUND_GUARD@),
                "these game-specific effects require the supported sm64 us extended rom")

            local amount = intensity / 100
            local ram = 0x80000000
            local ram_end = ram + emu.ram_size()
            local read8, read16, read32 = memory.read_u8, memory.read_u16, memory.read_u32
            local function inside(address, bytes)
                return address >= ram + 0x1000 and address <= ram_end - bytes
            end

            local function random(key)
                local value = (seed + key * 104729) % 2147483647
                value = (value * 48271) % 2147483647
                value = ((value + math.floor(value / 8192)) * 48271) % 2147483647
                return value / 2147483647
            end

            local function pick(key, size)
                return math.floor(random(key) * size) + 1
            end

            local function segment(index, offset, bytes)
                local base = read32(0x8033b400 + index * 4)
                local address = ram + base + offset
                if base >= 0x1000 and base % 8 == 0 and inside(address, bytes) then
                    return address
                end
            end

            local function permute(values, salt)
                local touched = false
                for i = #values, 2, -1 do
                    if random(salt + i) < amount then
                        local other = pick(salt + i + 211, i - 1)
                        values[i], values[other] = values[other], values[i]
                        touched = true
                    end
                end
                if not touched and #values > 1 then
                    local other = pick(salt + 313, #values - 1)
                    values[#values], values[other] = values[other], values[#values]
                end
            end

            if effects.textures then corruptor.set("texture_shuffle", seed, intensity) end
            if effects.goddard then corruptor.set("goddard_mesh", seed, intensity) end
            if effects.sfx then corruptor.set("sm64_sound_shuffle", seed, intensity) end

            local sky_table
            local function swap_sky_tiles()
                local address = segment(10, 0x20000, 80 * 4)
                if not address or address == sky_table then return end
                local tiles = {}
                for i = 1, 80 do
                    local pointer = read32(address + (i - 1) * 4)
                    if pointer < 0x0a000000 or pointer >= 0x0a020000 or pointer % 0x800 ~= 0 then return end
                    tiles[i] = pointer
                end
                permute(tiles, 719)
                for i, pointer in ipairs(tiles) do memory.patch_u32(address + (i - 1) * 4, pointer) end
                sky_table = address
            end

            local font_segment, seen_dialogs = nil, {}
            local function swap_glyphs(lut, first, last, salt)
                local slots, glyphs = {}, {}
                for code = first, last do
                    local ptr = read32(lut + code * 4)
                    if ptr >= 0x02000000 and ptr < 0x02007700 then
                        slots[#slots + 1], glyphs[#glyphs + 1] = lut + code * 4, ptr
                    end
                end
                permute(glyphs, salt)
                for index, ptr in ipairs(glyphs) do
                    if read32(slots[index]) ~= ptr then memory.patch_u32(slots[index], ptr) end
                end
            end

            local function is_letter(code) return code >= 10 and code <= 61 end

            local function shuffle_dialog(base)
                local id = read16(0x80331484)
                if id >= 170 or seen_dialogs[id] then return end
                local entry = read32(base + 0x10a68 + id * 4) - 0x02000000
                if entry < 0xffc8 or entry > 0x10a58 or (entry - 0xffc8) % 16 ~= 0 then return end
                local pointer = read32(base + entry + 12) - 0x02000000
                if pointer < 0x7d34 or pointer >= 0xffc8 then return end
                local text = base + pointer
                local letters = memory.read_bytes(text, math.min(1024, 0xffc8 - pointer))
                local words, groups = {}, {}
                local offset = 1
                while offset <= #letters and letters[offset] ~= 0xff do
                    local first = offset
                    while offset <= #letters and is_letter(letters[offset]) do offset = offset + 1 end
                    local size = offset - first
                    if size == 0 then
                        offset = offset + 1
                    else
                        local word = {first=first, size=size}
                        words[#words + 1] = word
                        local group = groups[size] or {}
                        group[#group + 1] = word
                        groups[size] = group
                    end
                end
                if offset > #letters then return end
                local replacements = {}
                for size, group in pairs(groups) do
                    local sources = {}
                    for i, word in ipairs(group) do sources[i] = word.first end
                    permute(sources, pointer + size * 47)
                    for index, word in ipairs(group) do replacements[word.first] = sources[index] end
                end
                for _, word in ipairs(words) do
                    local donor = replacements[word.first]
                    for i = 0, word.size - 1 do
                        local letter = letters[donor + i]
                        local key = pointer + word.first + i
                        if random(key + 819) < amount * 0.45 then
                            local base = letter < 36 and 10 or 36
                            letter = base + (letter - base + pick(key + 829, 25)) % 26
                        end
                        if letters[word.first + i] ~= letter then
                            memory.patch_u8(text + word.first + i - 1, letter)
                        end
                    end
                end
                seen_dialogs[id] = true
            end

            local function corrupt_text()
                local base = segment(2, 0, 0x10a68 + 170 * 4)
                if not base or read32(0x802da1b8) ~= 0x3c040201 or read32(0x802da1c0) ~= 0x24840a68
                    or read32(base + 0x10a68) ~= 0x0200ffc8 then return end
                if font_segment ~= base then
                    if read32(base + 0x7700) ~= 0x02000000 or read32(base + 0x77e8) ~= 0x02005900 then return end
                    swap_glyphs(base + 0x7700, 10, 35, 127)
                    swap_glyphs(base + 0x77e8, 10, 35, 161)
                    swap_glyphs(base + 0x77e8, 36, 61, 593)
                    swap_glyphs(base + 0x7700, 0, 9, 516)
                    font_segment, seen_dialogs = base, {}
                end
                shuffle_dialog(base)
            end

            local tick, attacks, next_jump, cursors = 0, {}, {}, {}
            local music_style = pick(391, 5)
            local pitch_steps = {-19, -12, -7, -3, 3, 7, 12, 19}
            local phrase_words = {0x27256da6, 0x253e61ca, 0x272471a3, 0x253a66c2}
            local function sequence_phrase(player)
                if read8(player + 5) ~= 3 then return end
                local data = read32(player + 0x14)
                if not inside(data, 0x1410) or read32(data + 0x273) ~= 0x900e1791
                    or read32(data + 0xe27) ~= 0x640d681b then return end
                for i, word in ipairs(phrase_words) do
                    if read32(data + 0xe17 + (i - 1) * 4) ~= word then return end
                end
                return data + 0xe17
            end

            local function jump_music(layer, channel, id, pc, sequence, sequence_id, phrase, phase)
                if not inside(pc, 4) or pc < sequence or pc - sequence >= 0x10000 then return end
                local depth = read8(layer + 0x6c)
                if depth > 4 then return end
                local scope = tostring(depth)
                for i = 0, depth - 1 do
                    scope = scope .. ":" .. read32(layer + 0x58 + i * 4) .. ":" .. read8(layer + 0x68 + i)
                end
                local current = cursors[layer]
                if not current or current.channel ~= channel or current.sequence ~= sequence
                    or current.id ~= sequence_id or current.scope ~= scope then
                    current = {channel=channel, sequence=sequence, id=sequence_id, scope=scope}
                    cursors[layer] = current
                end
                if current.pc ~= pc then
                    current.prior, current.prior_word = current.pc, current.word
                    current.pc, current.word = pc, read32(pc)
                end
                if tick < (next_jump[layer] or 0) or random(id + tick + 2001) >= amount * 0.14 then return end
                local target
                if phrase and pc >= phrase + 4 and pc <= phrase + 16 and (pc - phrase) % 4 == 0 then
                    target = phrase + 4 * (pick(phase + id + 373, 4) - 1)
                elseif current.prior and current.prior >= sequence and math.abs(current.prior - pc) <= 64
                    and read32(current.prior) == current.prior_word then
                    -- Revisit an observed command boundary in the same sequence, layer, and call scope.
                    target = current.prior
                end
                if target and target ~= pc then
                    memory.patch_u32(layer + 0x54, target)
                    next_jump[layer] = tick + 96 + math.floor((1 - amount) * 128)
                    cursors[layer] = nil
                end
            end

            local function distort_layer(layer, channel, phase, sequence, sequence_id, phrase)
                local id = (layer - 0x802241d8) / 0x80
                if id < 0 or id >= 52 or id % 1 ~= 0 or read32(layer + 0x50) ~= channel then return end
                local note, pc = read32(layer + 0x44), read32(layer + 0x54)
                if note == 0 or bit32.band(read8(layer), 0xa0) ~= 0x80 then
                    attacks[layer], cursors[layer] = nil, nil
                    return
                end
                local delay = read16(layer + 0x3c)
                local previous = attacks[layer]
                if not previous or previous.note ~= note or previous.pc ~= pc or delay > previous.delay then
                    previous = {note=note, pc=pc, shift=pitch_steps[pick(id * 37 + tick, #pitch_steps)]}
                    attacks[layer] = previous
                end
                previous.delay = delay
                local shift = 0
                if music_style == 2 or music_style == 5 then shift = pitch_steps[pick(phase + 91, #pitch_steps)] end
                if music_style >= 3 then shift = shift + previous.shift end
                local pitch = memory.read_original_float(layer + 0x20)
                if shift ~= 0 and pitch > 0 and pitch <= 16 then
                    memory.patch_float(layer + 0x20, math.max(0.02, math.min(8, pitch * 2^(shift * amount / 12))))
                end
                if sequence and inside(sequence, 4) then
                    jump_music(layer, channel, id, pc, sequence, sequence_id, phrase, phase)
                end
            end

            local function distort_music()
                tick = tick + 1
                local phase = math.floor(tick / 64)
                for index = 0, 1 do
                    local player = 0x80222618 + index * 0x140
                    if bit32.band(read8(player), 0x98) == 0x80 then
                        if music_style == 1 or music_style == 5 then
                            local bpm = 120 + (45 + random(phase + index * 131) * 210 - 120) * amount
                            memory.patch_u16(player + 0x0a, math.floor(bpm * 48 + 0.5))
                        end
                        if music_style ~= 1 then
                            local sequence = music_style >= 4 and read32(player + 0x14) or nil
                            local sequence_id = read8(player + 5)
                            local phrase = music_style >= 4 and sequence_phrase(player) or nil
                            for slot = 0, 15 do
                                local channel = read32(player + 0x2c + slot * 4)
                                local id = (channel - 0x802229d8) / 0xc0
                                if id >= 0 and id < 32 and id % 1 == 0 and read32(channel + 0x40) == player
                                    and bit32.band(read8(channel), 0x80) ~= 0 then
                                    for track = 0, 3 do
                                        distort_layer(read32(channel + 0x44 + track * 4), channel, phase,
                                            sequence, sequence_id, phrase)
                                    end
                                end
                            end
                        end
                    end
                end
            end

            @AUDIO@

            local function float_immediate(high, scale)
                local sign = bit32.band(high, 0x8000)
                local exponent = bit32.band(bit32.rshift(high, 7), 0xff)
                if exponent == 0 or exponent == 255 then return high end
                local mantissa = (1 + bit32.band(high, 0x7f) / 128) * scale
                while mantissa < 1 and exponent > 1 do mantissa, exponent = mantissa * 2, exponent - 1 end
                while mantissa >= 2 and exponent < 254 do mantissa, exponent = mantissa / 2, exponent + 1 end
                return sign + exponent * 128 + math.max(0, math.min(127, math.floor((mantissa - 1) * 128)))
            end

            local function patch_constant(address, word, scale)
                if read32(address) == word then
                    local high = word % 65536
                    memory.patch_u32(address, word - high + float_immediate(high, scale))
                end
            end

            local function mario_asm()
                local walking = 1 - (0.48 + random(221) * 0.40) * amount
                if read32(0x80265274) == 0x44812000 and read32(0x80265284) == 0x44813000 then
                    patch_constant(0x80265270, 0x3c0141c0, walking)
                    patch_constant(0x80265280, 0x3c014200, walking)
                end
                local jump = 1 + (random(311) < 0.5 and -0.68 or 1.30 + random(569) * 0.65) * amount
                if read32(0x80252738) == 0x0c0948f2 and read32(0x8025273c) == 0x3c063e80 then
                    patch_constant(0x80252734, 0x3c054228, jump)
                end
                if read32(0x802527fc) == 0x0c0948f2 and read32(0x80252800) == 0x3c063e80 then
                    patch_constant(0x802527f8, 0x3c054228, jump)
                end
                if read32(0x80253008) == 0x44815000 and read32(0x8025300c) == 0xc5c80054 then
                    patch_constant(0x80253004, 0x3c0141a0, 1 + (random(61) * 1.75 - 0.8) * amount)
                end
                if read32(0x8025668c) == 0x44815000 and read32(0x80256690) == 0xc508004c then
                    patch_constant(0x80256688, 0x3c013f80, 1 + (random(61 + 7) * 2.5 - 0.8) * amount)
                end
            end

            local asm_choice = function() return effects.asm end
            local reset_asm = function() end
            @ASM@

            if asm_choice(2) and read32(0x80289780) == 0x848e0000 and read32(0x80289784) == 0x00ae7823 then
                local gain = 1 + (random(913) < 0.5 and -0.85 or 2.4) * amount
                event.oninstruction(0x8028977c, 0x27bdfff8, function()
                    local step = emu.getregister("r6")
                    if step > 0 and step <= 0x4000 then
                        return math.max(1, math.min(0x6000, math.floor(step * gain + 0.5)))
                    end
                end, 6)
            end

            local goddard = {0x8018e6fc, 0x8018e720, 0x8018e744}
            local patched_goddard = {}
            local function distort_goddard()
                if read32(0x8018e660) ~= 0x27bdff38 or read32(0x8018e664) ~= 0xafbf0034
                    or read32(0x8018e700) ~= 0x44819800 then return end
                for index, address in ipairs(goddard) do
                    local word = read32(address)
                    if word ~= patched_goddard[address] and math.floor(word / 65536) == 0x3c01 then
                        local scale = 1 - (0.40 + random(index + 40) * 0.58) * amount
                        if effects.asm and random(index + 535) >= 0.5 then scale = 1 + (1 + random(index + 655)) * amount end
                        patch_constant(address, word, scale)
                        patched_goddard[address] = read32(address)
                    end
                end
            end

            local function distort_movement()
                local mario = read32(0x8033b1f8)
                if not inside(mario, 0x260) or mario % 4 ~= 0 or read16(mario) ~= 0x18 then return end
                local speed = memory.read_original_float(0x8033b1c4)
                if math.abs(speed) >= 1 and math.abs(speed) <= 80 then
                    local gain = 1 + (random(83) * 2.2 - 0.85) * amount
                    memory.patch_float(0x8033b1c4, math.max(-80, math.min(80, speed * gain)))
                end
            end

            local function update()
                if effects.textures then swap_sky_tiles() end
                if effects.text then corrupt_text() end
                if asm_choice(1) then mario_asm() end
                if asm_choice(512) then distort_goddard() end
                if asm_choice(16) then apply_extra_asm() end
                if effects.logic then distort_movement() end
            end

            if sm64@DRIVER_STATE@ then
                update()
                event.onframe(update)
                event.onloadstate(function()
                    tick, attacks, next_jump, cursors = 0, {}, {}, {}
                    @SOUND_RESET@
                    sky_table, font_segment, seen_dialogs = nil, nil, {}
                    patched_goddard = {}
                    reset_asm()
                    update()
                end)
            end
            """.replace("@SM64@", TimeCorruption.SM64_US_EXTENDED);
}
