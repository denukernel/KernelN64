-- presets 1–4 are the original distortions. presets 5–8 slow and randomize the music layers.
local preset = 1
-- sound-effect gain as a percentage of the game mix, from 10 to 100.
local sfx_volume_percent = 10

local presets = {
    {name="broken orbit", bpm={112,180,148,222}, step=30,
        notes={0,12,-7,7,-12,17,-3,9}, gate={72,176,104,204},
        spacing={0.70,1.35,0.90,1.65}, accent={1.25,0.55,1.10,0.85}, sfx=7, gain=1.42, pan="orbit"},
    {name="gravity well", bpm={72,88,144,64}, step=45,
        notes={-19,-12,-7,-16,-9,-5,-15,-3}, gate={16,48,80,128},
        spacing={1.55,1.20,0.80,1.40}, accent={1.22,0.70,1.15,0.88}, sfx=-9, gain=1.55, pan="crawl"},
    {name="signal shred", bpm={260,92,288,128}, step=12,
        notes={19,-12,12,-6,16,-9,7,-15}, gate={216,24,236,144},
        spacing={0.45,1.60,0.60,1.20}, accent={1.32,0.22,1.18,0.48}, sfx=12, gain=1.50, pan="stutter"},
    {name="mirror relay", bpm={152,212,108,176}, step=24,
        notes={7,-7,19,-19,12,-12,4,-4}, gate={48,200,80,208},
        spacing={0.60,1.45,1.35,0.72}, accent={1.20,0.46,1.26,0.58}, sfx=-5, gain=1.36, pan="relay"},
    {name="sonar drift", bpm={86,76,92,68}, step=36, seed=15401,
        notes={-12,-7,-5,-2,2,5,7,12}, gate={20,48,92,156},
        spacing={1.25,1.55,1.80,2.10}, accent={1.25,0.72,1.10,0.88}, sfx=5, gain=1.42, pan="crawl"},
    {name="deep freeze", bpm={48,56,44,62}, step=42, seed=27281,
        notes={-24,-19,-16,-12,-9,-7,-4,0}, gate={8,24,48,88},
        spacing={1.65,1.95,2.20,2.60}, accent={1.20,0.86,1.10,0.74}, sfx=-12, gain=1.55, pan="crawl"},
    {name="broken beacon", bpm={78,58,96,66}, step=32, seed=35729,
        notes={-19,-12,-6,0,6,12,16,19}, gate={52,116,176,228},
        spacing={1.20,1.45,1.95,2.35}, accent={1.32,0.38,1.12,0.52}, sfx=9, gain=1.48, pan="stutter"},
    {name="drifting echo", bpm={62,72,54,80}, step=39, seed=49331,
        notes={-16,-12,-9,-7,-3,3,7,12}, gate={12,36,80,124},
        spacing={1.35,1.65,2.00,2.45}, accent={1.18,0.62,1.26,0.82}, sfx=-7, gain=1.40, pan="relay"},
}
local effect = assert(presets[preset], "choose an alien audio preset from 1 to 8")
assert(type(sfx_volume_percent) == "number" and sfx_volume_percent >= 10 and sfx_volume_percent <= 100,
    "set sfx_volume_percent to a number from 10 to 100")

-- addresses and struct offsets are for the verified sm64 us extended rom.
-- us audio fields follow n64decomp/sm64 src/audio/{internal.h,effects.c,seqplayer.c}.
local rom_hash = "5cd3a174dede8bd9dc1cac671a7a5459600db1dc6d2c556a09de11f1374bc5a0"
local players, player_size = 0x80222618, 0x140
local channels, channel_size, channel_count = 0x802229d8, 0xc0, 32
local layers, layer_size, layer_count = 0x802241d8, 0x80, 52
local tempo_offset, channels_offset, owner_offset = 0x0a, 0x2c, 0x40
local volume_scale, channel_pan, pan_weight = 0x1c, 0x24, 0x28
local layer_pitch, layer_velocity, layer_pan = 0x20, 0x24, 0x28
local layer_delay, layer_release, layer_note, layer_owner, layer_pc = 0x3c, 0x3e, 0x44, 0x50, 0x54
local bank_status, bank_entries = 0x802214d0, 0x80226b60
local sfx_ratio = 2^(effect.sfx / 12)
local sfx_gain = sfx_volume_percent / 100
local allocations = {}
local playing_notes = {}
local ram_end = 0x80000000 + emu.ram_size()
local tick = 0
local random_state

local function guard()
    assert(emu.romhash() == rom_hash, "alien audio needs the verified sm64 us extended rom")
    assert(memory.read_u32(0x8031e258) == 0x3c118022
        and memory.read_u32(0x8031e278) == 0x26312618
        and memory.read_u32(0x8031ce64) == 0x3c028022
        and memory.read_u32(0x8031ce68) == 0x8c426b60
        and memory.read_u32(0x8031c1ac) == 0x00802825,
        "audio layout mismatch or the original alien audio gameshark code is active")
end

local function pointer(field, bytes)
    local address = memory.read_u32(field)
    if address >= 0x80001000 and address <= ram_end - bytes and address % 4 == 0 then
        return address
    end
end

local function tune_sample(sound)
    if not pointer(sound, 20) then return end
    local tuning = memory.read_original_float(sound + 4)
    if tuning > 0 and tuning <= 32 then
        memory.patch_float(sound + 4, tuning * sfx_ratio)
    end
end

local function tune_sfx_banks()
    local entries = pointer(bank_entries, 11 * 12)
    if not entries then return end
    -- these are the banks listed by the us sound player, sequence 00.
    for bank = 0, 10 do
        local status = memory.read_u8(bank_status + bank)
        local entry = entries + bank * 12
        if status < 2 or status > 5 then
            allocations[bank] = nil
        else
            local instruments = memory.read_u8(entry + 1)
            local drums = memory.read_u8(entry + 2)
            local instrument_table = pointer(entry + 4, instruments * 4)
            local drum_table = pointer(entry + 8, drums * 4)
            local stamp = table.concat({entries, instrument_table or 0, drum_table or 0, instruments, drums}, ":")
            if allocations[bank] ~= stamp then
                if instrument_table and instruments <= 128 then
                    for slot = 0, instruments - 1 do
                        local instrument = pointer(instrument_table + slot * 4, 32)
                        if instrument then
                            tune_sample(instrument + 8)
                            tune_sample(instrument + 16)
                            tune_sample(instrument + 24)
                        end
                    end
                end
                if drum_table and drums <= 128 then
                    for slot = 0, drums - 1 do
                        local drum = pointer(drum_table + slot * 4, 16)
                        if drum then tune_sample(drum + 4) end
                    end
                end
                allocations[bank] = stamp
            end
        end
    end
end

local function reset()
    guard()
    allocations = {}
    playing_notes = {}
    tick = 0
    random_state = effect.seed
end

local function roll(count)
    random_state = (random_state * 48271) % 2147483647
    return random_state % count + 1
end

local function pan(slot, phase)
    if effect.pan == "crawl" then return 0.5 + 0.38 * math.sin(tick / 36 + slot) end
    if effect.pan == "stutter" then return (slot + phase) % 2 == 0 and 0.12 or 0.88 end
    if effect.pan == "relay" then return (math.floor(slot / 2) + phase) % 2 == 0 and 0.20 or 0.80 end
    return 0.5 + 0.41 * math.sin(tick / 13 + slot * 1.7)
end

local function shape_layer(layer, channel, slot, track, phase)
    local note = memory.read_u32(layer + layer_note)
    if bit32.band(memory.read_u8(layer), 0xa0) ~= 0x80 or note == 0 then
        playing_notes[layer] = nil
        return
    end

    local lane = slot * 3 + track
    local remaining = memory.read_s16(layer + layer_delay)
    local pc = memory.read_u32(layer + layer_pc)
    local previous = playing_notes[layer]
    local attack = not previous or previous.channel ~= channel or previous.note ~= note
        or previous.pc ~= pc or remaining > previous.remaining
    local current = previous
    if attack then
        current = {channel=channel, note=note, pc=pc}
        if effect.seed then
            -- hold a new set of choices for this attack until the layer starts another note.
            current.cell = roll(#effect.gate)
            current.shift = effect.notes[roll(#effect.notes)]
            current.pan = 0.16 + (roll(9) - 1) * 0.085
        end
        playing_notes[layer] = current
    end
    local cell = current.cell or (phase + lane) % #effect.gate + 1
    -- adjust each attack once. a countdown that is already running must keep ticking.
    if attack and remaining >= 3 and remaining <= 192 then
        remaining = math.max(2, math.min(256, math.floor(remaining * effect.spacing[cell] + 0.5)))
        memory.patch_u16(layer + layer_delay, remaining)
        memory.patch_u16(layer + layer_release, math.min(remaining - 1, math.floor(remaining * effect.gate[cell] / 256)))
    end
    current.remaining = remaining

    local pitch = memory.read_original_float(layer + layer_pitch)
    if pitch > 0 and pitch <= 16 then
        local shift = current.shift or effect.notes[(lane + phase) % #effect.notes + 1]
        memory.patch_float(layer + layer_pitch, math.max(0.02, math.min(8, pitch * 2^(shift / 12))))
    end
    local velocity = memory.read_original_float(layer + layer_velocity)
    if velocity > 0 and velocity <= 16129 then
        memory.patch_float(layer + layer_velocity, math.min(16129, velocity * effect.accent[cell]))
    end
    memory.patch_float(layer + layer_pan, current.pan or pan(lane, phase))
end

local function shape_notes(channel, slot, phase)
    for track = 0, 3 do
        local layer = memory.read_u32(channel + 0x44 + track * 4)
        local offset = layer - layers
        if offset >= 0 and offset < layer_size * layer_count and offset % layer_size == 0
            and memory.read_u32(layer + layer_owner) == channel then
            shape_layer(layer, channel, slot, track, phase)
        end
    end
end

local function scale_volume(channel, gain)
    local native = memory.read_original_float(channel + volume_scale)
    if native > 0 and native <= 2 then
        memory.patch_float(channel + volume_scale, math.min(2, native * gain))
    end
end

local function mix_music_channel(channel, slot, phase)
    -- boost instruments before the game mix, without raising muted channels.
    scale_volume(channel, effect.gain + 0.14 * math.sin(tick / 20 + slot * 0.9))
    memory.patch_float(channel + channel_pan, pan(slot, phase))
    memory.patch_float(channel + pan_weight, 0.2)
    shape_notes(channel, slot, phase)
end

local function update()
    -- reject the historical instruction patch even if it is enabled after startup.
    assert(memory.read_u32(0x8031c1ac) == 0x00802825, "disable the original alien audio gameshark code")
    tick = tick + 1
    if (tick - 1) % 30 == 0 then tune_sfx_banks() end
    local phase = math.floor((tick - 1) / effect.step)
    for index = 0, 2 do
        local player = players + index * player_size
        local is_music = index < 2
        -- enabled with neither the sequence nor its sound bank currently loading.
        if bit32.band(memory.read_u8(player), 0x98) == 0x80 then
            if is_music then
                memory.patch_u16(player + tempo_offset, effect.bpm[phase % #effect.bpm + 1] * 48)
            end
            for slot = 0, 15 do
                local channel = memory.read_u32(player + channels_offset + slot * 4)
                local offset = channel - channels
                if offset >= 0 and offset < channel_size * channel_count and offset % channel_size == 0
                    and memory.read_u32(channel + owner_offset) == player
                    and bit32.band(memory.read_u8(channel), 0x80) ~= 0 then
                    if is_music then
                        mix_music_channel(channel, slot, phase)
                    else
                        scale_volume(channel, sfx_gain)
                    end
                end
            end
        end
    end
end

reset()
event.onloadstate(reset)
event.onframe(update)
print("alien audio active: " .. effect.name .. " (preset " .. preset .. ", sfx " .. sfx_volume_percent .. "%)")
