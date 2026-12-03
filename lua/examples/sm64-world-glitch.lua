-- sm64 us vanilla or compatible extended rom. edit the settings, then restart the script.
local sfx_volume_percent = 30
local projection = {
    strength = 92, seed = 13579, -- strength 0–100, signed 32-bit seed
    scale_x = 0.16, scale_y = 1, -- scale at full strength; 1 keeps the original size
    offset_x = 0, offset_y = 0, -- fixed shift in normalized screen coordinates
    jitter_x = 0.09, jitter_y = 0, -- maximum seeded shift on each axis
}
local play_sound = {pc = 0x8031eb00, instruction = 0x3c068033, next_instruction = 0x24c62f44}
local cannon_route = {
    enabled = true,
    sound = 0x30478081, -- cannon opening
    sound_register = 4, position_register = 5,
    global_banks = {[2] = true}, mario_banks = {[0] = true, [1] = true},
    mario_pointer = 0x8033b1f8, sound_position = 0x54, discrete_flag = 0x80,
}

local ram = 0x80000000
local ram_end = ram + emu.ram_size()
local mario_state, segments = 0x8033b170, 0x8033b400
local players, player_size = 0x80222618, 0x140
local channels, layers = 0x802229d8, 0x802241d8
local frames = 0
local sky, fonts, attack_frames = nil, nil, {}
local pose_id, pose_data, angles
local rotation_tracks = {5, 8, 14, 20, 26, 34, 43, 53}
local bpms = {58, 46, 72, 52}
local semitones = {-17, 7, -12, 11, -5, 3, -9, 15}
local spacing = {1.45, 1.90, 1.20, 2.15}
local release = {26, 202, 96, 164}
local accents = {1.25, 0.50, 1.12, 0.80}

assert(type(event.oninstruction) == "function" and type(corruptor.projection) == "function",
    "world glitch needs a kerneln64 build with lua instruction and projection hooks")
-- extenders can change rom storage while keeping the stock us game code in ram.
assert(memory.read_u32(0x80246000) == 0x3c088034 and memory.read_u32(0x80246020) == 0x21080008
    and memory.read_u32(0x8031e258) == 0x3c118022 and memory.read_u32(0x8031e278) == 0x26312618
    and memory.read_u32(play_sound.pc) == play_sound.instruction
    and memory.read_u32(play_sound.pc + 4) == play_sound.next_instruction,
    "world glitch needs the stock sm64 us code layout in a vanilla or extended rom")
assert(type(sfx_volume_percent) == "number" and sfx_volume_percent >= 10 and sfx_volume_percent <= 100,
    "set sfx_volume_percent from 10 to 100")
assert(type(projection.strength) == "number" and projection.strength >= 0 and projection.strength <= 100,
    "set projection strength from 0 to 100")

local function inside(address, size)
    return address >= ram + 0x1000 and address <= ram_end - size
end

local function segment_address(number, offset, size)
    local base = memory.read_u32(segments + number * 4)
    local address = ram + base + offset
    if base >= 0x1000 and base % 8 == 0 and inside(address, size) then return address end
end

local function distort_mario()
    local mario = memory.read_u32(mario_state + 0x88)
    if not inside(mario, 0x260) or memory.read_u16(mario) ~= 0x18 then return end
    local anim = memory.read_u32(mario + 0x3c)
    local dma = memory.read_u32(mario_state + 0xa0)
    if not inside(anim, 0x18) or not inside(dma, 12) or memory.read_u32(dma + 8) ~= anim then return end
    local length = memory.read_u32(anim + 0x14)
    local values = ram + memory.read_u32(anim + 0x0c)
    local index = ram + memory.read_u32(anim + 0x10)
    local ending = anim + length
    if length < 0x30 or length > 0x6000 or not inside(anim, length) or values < anim + 0x18
        or index < anim + 0x18 or index % 2 ~= 0 or values % 2 ~= 0 or index == values then return end
    local index_end = index < values and values or ending
    local value_end = values < index and index or ending
    if index + 12 > index_end or index >= ending or values >= ending then return end
    local id = memory.read_u16(mario + 0x38)
    if id ~= pose_id or anim ~= pose_data then pose_id, pose_data, angles = id, anim, {} end

    local root = {}
    for axis = 0, 2 do
        local field = index + axis * 4
        local start = memory.read_u16(field + 2)
        root[axis + 1] = {start, start + memory.read_u16(field)}
    end
    local airborne = bit32.band(memory.read_u32(mario_state + 0x0c), 0x800) ~= 0
    local phase = math.floor(frames / (airborne and 4 or 8))
    local frame = math.max(0, memory.read_s16(mario + 0x40))
    local patched = {}
    for order, track in ipairs(rotation_tracks) do
        local entry = index + 4 * track
        if entry + 4 <= index_end then
            local count, start = memory.read_u16(entry), memory.read_u16(entry + 2)
            if count > 0 and values + 2 * (start + count) <= value_end then
                local twist = math.floor(math.sin(phase + order * 1.7) * (airborne and 0x4600 or 0x2900))
                for ahead = 0, 2 do
                    local sample = start + math.min(count - 1, frame + ahead)
                    local address = values + 2 * sample
                    local is_root = false
                    for _, range in ipairs(root) do
                        if sample >= range[1] and sample < range[2] then is_root = true end
                    end
                    if not is_root and not patched[address] then
                        angles[address] = angles[address] or memory.read_s16(address)
                        memory.patch_u16(address, (angles[address] + twist) % 65536)
                        patched[address] = true
                    end
                end
            end
        end
    end
end

local function scramble_sky()
    local tiles = segment_address(0x0a, 0x20000, 80 * 4)
    if not tiles then return end
    local phase = math.floor(frames / 18)
    if not sky or sky.address ~= tiles then
        local original = {}
        for i = 0, 79 do
            local tile = memory.read_u32(tiles + i * 4)
            if tile < 0x0a000000 or tile >= 0x0a020000 or tile % 0x800 ~= 0 then return end
            original[i] = tile
        end
        sky = {address=tiles, original=original}
    end
    if sky.phase == phase then return end
    for i = 0, 79 do
        local row, column = math.floor(i / 10), i % 10
        local source_row = (row * 3 + phase * 3 + math.floor(column / 3)) % 8
        local source_column = (column * 5 + row + phase * 2) % 8
        memory.patch_u32(tiles + i * 4, sky.original[source_row * 10 + source_column])
    end
    sky.phase = phase
end

local function capture_font(offset, last, mark, width, rgba)
    local lut = segment_address(2, offset, 4 * (last + 1))
    if not lut then return end
    local glyphs, letters = {}, {}
    for i = 0, last do
        local pointer = memory.read_u32(lut + 4 * i)
        if pointer >= 0x02000000 and pointer < 0x02007700 then
            glyphs[i] = pointer
            if i >= 10 and i ~= mark then letters[#letters + 1] = pointer end
        end
    end
    if #letters < 10 or not glyphs[mark] then return end
    local bytes = rgba and 2 or 1
    local texture = segment_address(2, glyphs[mark] - 0x02000000, width * width * bytes)
    if not texture then return end
    -- draw a hash glyph over an existing slot in each font's native format.
    for y = 0, width - 1 do
        for x = 0, width - 1 do
            local u, v = math.floor(x * 8 / width), math.floor(y * 8 / width)
            local ink = ((u == 2 or u == 5) and v >= 1 and v <= 6)
                or ((v == 2 or v == 5) and u >= 1 and u <= 6)
            local address = texture + (y * width + x) * bytes
            if rgba then memory.patch_u16(address, ink and 0xffff or 0)
            else memory.patch_u8(address, ink and 0xff or 0) end
        end
    end
    return {lut=lut, glyphs=glyphs, letters=letters, hash=glyphs[mark]}
end

local function garble_text()
    local base = segment_address(2, 0, 0x7be8)
    if not base then return end
    if not fonts or fonts.base ~= base then
        local hud = capture_font(0x7700, 0x23, 8, 16, true)
        local dialog = capture_font(0x77e8, 0x3d, 0x3b, 8, false)
        fonts = {base=base, active={}}
        if hud then fonts.active[#fonts.active + 1] = hud end
        if dialog then fonts.active[#fonts.active + 1] = dialog end
    end
    local phase = math.floor(frames / 48)
    if fonts.phase == phase then return end
    for _, font in ipairs(fonts.active) do
        for code in pairs(font.glyphs) do
            local pattern = (code * 13 + phase * 7) % 61
            local replacement = font.letters[pattern % #font.letters + 1]
            if pattern % 6 == 0 or (code < 10 and phase % 3 == 0) then replacement = font.hash end
            memory.patch_u32(font.lut + code * 4, replacement)
        end
    end
    fonts.phase = phase
end

local function break_layer(layer, channel, slot, track, phase)
    if layer < layers or layer >= layers + 52 * 0x80 or (layer - layers) % 0x80 ~= 0
        or memory.read_u32(layer + 0x50) ~= channel then return end
    local note = memory.read_u32(layer + 0x44)
    if bit32.band(memory.read_u8(layer), 0xa0) ~= 0x80 or note == 0 then
        attack_frames[layer] = nil
        return
    end
    local remaining, pc = memory.read_s16(layer + 0x3c), memory.read_u32(layer + 0x54)
    local last = attack_frames[layer]
    local index = (slot * 3 + track + phase) % 4 + 1
    if remaining >= 3 and remaining <= 160 and (not last or last.note ~= note
        or last.pc ~= pc or remaining > last.remaining) then
        remaining = math.min(240, math.floor(remaining * spacing[index] + 0.5))
        memory.patch_u16(layer + 0x3c, remaining)
        memory.patch_u16(layer + 0x3e, math.floor(remaining * release[index] / 256))
    end
    attack_frames[layer] = {note=note, pc=pc, remaining=remaining}

    local pitch = memory.read_original_float(layer + 0x20)
    if pitch > 0 and pitch <= 16 then
        local shift = semitones[(slot * 3 + track + phase * 3) % #semitones + 1]
        memory.patch_float(layer + 0x20, math.max(0.02, math.min(8, pitch * 2^(shift / 12))))
    end
    local velocity = memory.read_original_float(layer + 0x24)
    if velocity > 0 and velocity <= 16129 then
        memory.patch_float(layer + 0x24, math.min(16129, velocity * accents[index]))
    end
    memory.patch_float(layer + 0x28, (track + slot + phase) % 2 == 0 and 0.20 or 0.80)
end

local function distort_audio()
    local phase = math.floor(frames / 33)
    for index = 0, 2 do
        local player = players + index * player_size
        local music = index < 2
        if bit32.band(memory.read_u8(player), 0x98) == 0x80 then
            if music then memory.patch_u16(player + 0xa, bpms[phase % #bpms + 1] * 48) end
            for slot = 0, 15 do
                local channel = memory.read_u32(player + 0x2c + 4 * slot)
                if channel >= channels and channel < layers and (channel - channels) % 0xc0 == 0
                    and memory.read_u32(channel + 0x40) == player
                    and bit32.band(memory.read_u8(channel), 0x80) ~= 0 then
                    local gain = memory.read_original_float(channel + 0x1c)
                    if gain > 0 and gain <= 2 then
                        memory.patch_float(channel + 0x1c, math.min(2, gain * (music and 1.35 or sfx_volume_percent / 100)))
                    end
                    if music then
                        memory.patch_float(channel + 0x28, 0.20)
                        for track = 0, 3 do
                            break_layer(memory.read_u32(channel + 0x44 + 4 * track), channel, slot, track, phase)
                        end
                    end
                end
            end
        end
    end
end

local function route_cannon_sound()
    local sound = emu.getregister("r" .. cannon_route.sound_register)
    local bank = bit32.rshift(sound, 28)
    if cannon_route.global_banks[bank] then return cannon_route.sound end
    if not cannon_route.mario_banks[bank] or bit32.band(sound, cannon_route.discrete_flag) == 0 then return end
    local mario = memory.read_u32(cannon_route.mario_pointer)
    local position = emu.getregister("r" .. cannon_route.position_register)
    if inside(mario, cannon_route.sound_position + 12) and position == mario + cannon_route.sound_position then
        return cannon_route.sound
    end
end

local amount = projection.strength / 100
if amount > 0 then
    corruptor.projection({
        scale_x = 1 + (projection.scale_x - 1) * amount,
        scale_y = 1 + (projection.scale_y - 1) * amount,
        offset_x = projection.offset_x * amount, offset_y = projection.offset_y * amount,
        jitter_x = projection.jitter_x * amount, jitter_y = projection.jitter_y * amount,
    }, projection.seed)
end
if cannon_route.enabled then
    event.oninstruction(play_sound.pc, play_sound.instruction, route_cannon_sound, cannon_route.sound_register)
end
event.onframe(function()
    frames = frames + 1
    distort_mario()
    scramble_sky()
    garble_text()
    distort_audio()
end)
event.onloadstate(function()
    frames, sky, fonts, attack_frames = 0, nil, nil, {}
    pose_id, pose_data, angles = nil, nil, nil
end)
print("world glitch active: thin world, broken sky and text, slow layer music and cannon sounds")
