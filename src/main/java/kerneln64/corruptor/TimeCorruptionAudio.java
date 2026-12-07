package kerneln64.corruptor;

/** Sound Sequencer recipe for the verified US music and SFX sequence players. */
final class TimeCorruptionAudio {
    private TimeCorruptionAudio() {}

    static final String EVENT_LUA = """
            local function reset_sound_sequencer()
                if effects.sound_sequencer then corruptor.sound_sequencer(sound_mode, seed, intensity) end
            end

            reset_sound_sequencer()
            if effects.music then event.onsm64("audio_mix", distort_music) end
            """;

    static final String DRIVER_LUA = """
            local function reset_sound_sequencer()
                if not effects.sound_sequencer then return end
                local address, byte = corruptor.audio_driver_patch(sound_mode, seed, intensity)
                memory.patch_u8(address, byte)
            end

            reset_sound_sequencer()
            if effects.music then event.onsm64("audio_mix", distort_music) end
            """;

    static final String LUA = """
            local sound_tick, sound_attacks = 0, {}
            local function reset_sound_sequencer()
                sound_tick, sound_attacks = 0, {}
            end

            local sound_modes = {pitch_drift=true, tempo_swing=true, rhythm_gate=true, remix=true}
            local bend_steps = {-14, -9, -5, 4, 8, 13}
            local accents = {1, 0.2, 0.62, 0.35, 1, 0.48, 0.82, 0.24}
            local function scale_audio_float(address, factor, maximum)
                local original = memory.read_original_float(address)
                if not (original > 0 and original <= maximum) then return end
                local changed = math.min(maximum, original * factor)
                if math.abs(memory.read_float(address) - changed) > 0.0001 then
                    memory.patch_float(address, changed)
                end
            end

            local function remix_shift(layer, channel, note, key)
                local pc, delay = read32(layer + 0x54), read16(layer + 0x3c)
                local previous = sound_attacks[layer]
                if not previous or previous.channel ~= channel or previous.note ~= note
                    or previous.pc ~= pc or delay > previous.delay then
                    local choice = pick(key + pc + sound_tick * 73, #bend_steps)
                    previous = {channel=channel, note=note, pc=pc, shift=bend_steps[choice]}
                    sound_attacks[layer] = previous
                end
                previous.delay = delay
                return previous.shift
            end

            local function distort_channel(channel, key, phase, progress, pulse, swing)
                local field, maximum, factor = 0x34, 16, 1
                if sound_mode == "rhythm_gate" then
                    local pattern = pick(key + math.floor(pulse / #accents) * 131, #accents)
                    local accent = accents[1 + (pulse + pattern - 1) % #accents]
                    field, maximum, factor = 0x2c, 4, 1 - (1 - accent) * amount
                elseif sound_mode == "tempo_swing" then
                    -- Change SFX sample speed while leaving the sound command clock intact.
                    factor = 1 + swing * amount
                elseif sound_mode == "pitch_drift" then
                    local first = bend_steps[pick(key + phase * 101, #bend_steps)]
                    local last = bend_steps[pick(key + (phase + 1) * 101, #bend_steps)]
                    factor = 2^((first + (last - first) * progress) * amount / 12)
                end
                for slot = 0, 3 do
                    local layer = read32(channel + 0x44 + slot * 4)
                    local index = (layer - 0x802241d8) / 0x80
                    if index >= 0 and index < 52 and index % 1 == 0 and read32(layer + 0x50) == channel then
                        local note = read32(layer + 0x44)
                        if note ~= 0 and bit32.band(read8(layer), 0xa0) == 0x80 then
                            local gain = factor
                            if sound_mode == "remix" then
                                gain = 2^(remix_shift(layer, channel, note, key + slot * 17) * amount / 12)
                            end
                            scale_audio_float(layer + field, gain, maximum)
                        else
                            sound_attacks[layer] = nil
                        end
                    end
                end
            end

            local function distort_sound_sequencer()
                -- Sequence processing has computed these layer properties. The note mixer consumes them next.
                -- Players 0 and 1 are music. Player 2 runs the sound effect command sequence.
                sound_tick = sound_tick + 1
                local phase = math.floor((sound_tick - 1) / 96)
                local progress = ((sound_tick - 1) % 96) / 96
                local pulse = math.floor((sound_tick - 1) / 24)
                local swing = 0
                if sound_mode == "tempo_swing" then
                    swing = (pulse % 2 == 0 and 0.62 or -0.46) * (0.60 + 0.40 * random(7193 + phase * 101))
                end
                for index = 0, 2 do
                    local player = 0x80222618 + index * 0x140
                    if bit32.band(read8(player), 0x98) == 0x80 then
                        if sound_mode == "tempo_swing" and index < 2 then
                            local maximum = read16(0x80226b7c)
                            local original = memory.read_original_u16(player + 0x0a)
                            if maximum >= 5760 and maximum < 0x8000 and original > 0 and original <= maximum then
                                local value = math.max(1, math.min(maximum, math.floor(original * (1 + swing * amount) + 0.5)))
                                if read16(player + 0x0a) ~= value then memory.patch_u16(player + 0x0a, value) end
                            end
                        else
                            for slot = 0, 15 do
                                local channel = read32(player + 0x2c + slot * 4)
                                local id = (channel - 0x802229d8) / 0xc0
                                if id >= 0 and id < 32 and id % 1 == 0 and read32(channel + 0x40) == player
                                    and bit32.band(read8(channel), 0x80) ~= 0 then
                                    distort_channel(channel, 8191 + index * 503 + slot * 37, phase, progress, pulse, swing)
                                end
                            end
                        end
                    end
                end
            end

            if effects.sound_sequencer then
                assert(sound_modes[sound_mode], "choose a sound sequencer mode")
                if sound_mode == "remix" and not effects.sfx then corruptor.set("sm64_sound_shuffle", seed, intensity) end
                event.onsm64("audio_mix", function()
                    if effects.music then distort_music() end
                    distort_sound_sequencer()
                end)
            elseif effects.music then
                event.onsm64("audio_mix", distort_music)
            end
            """;
}
