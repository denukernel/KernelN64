-- sm64 us extended. changes render data for mario and the final bowser.
local mario_colors = true
local color_interval = 24 -- video interrupts between color changes

local mario_state = 0x8033b170
local level_number = 0x8032ddf8
local segment_table = 0x8033b400
local object_pool, object_size, object_count = 0x8033d488, 0x260, 240
local final_bowser_level = 0x22
local gfx_y, gfx_scale, gfx_animation, gfx_anim_id, gfx_frame = 0x24, 0x2c, 0x3c, 0x38, 0x40
local ram_start = 0x80000000
local ram_end = ram_start + emu.ram_size()

-- skip the first three channels, which carry root translation.
local rotation_tracks = {5, 8, 14, 20, 26, 34, 43, 53}
local palettes = {
    {0xe86728, 0x358dc4, 0xf3ca61},
    {0x8d55b6, 0x47bf88, 0x7abbe4},
    {0xbf4c68, 0xdca92d, 0x6ea568},
    {0x367fc2, 0xe37950, 0xd485c2},
}
local tick, light_base, bowser, bowser_tick = 0, nil, nil, 0
local animation_id, animation_address, original_angles

assert(emu.romhash() == "5cd3a174dede8bd9dc1cac671a7a5459600db1dc6d2c556a09de11f1374bc5a0",
    "model distortion needs the verified sm64 us extended rom")
assert(type(color_interval) == "number" and color_interval >= 24,
    "set color_interval to 24 video interrupts or more")

local function in_ram(address, size)
    return address >= ram_start + 0x1000 and address <= ram_end - size
end

local function segment_base(index)
    local physical = memory.read_u32(segment_table + 4 * index)
    local address = ram_start + physical
    if physical % 8 == 0 and in_ram(address, 0x100) then return address end
end

local function is_object(address)
    local offset = address - object_pool
    return offset >= 0 and offset < object_size * object_count and offset % object_size == 0
        and memory.read_u16(address) == 0x18
        and bit32.band(memory.read_u16(address + 0x74), 1) ~= 0
end

local function stretch_model(object, x, y, z)
    local address = object + gfx_scale
    local sx = memory.read_original_float(address)
    local sy = memory.read_original_float(address + 4)
    local sz = memory.read_original_float(address + 8)
    if sx > 0 and sx <= 8 and sy > 0 and sy <= 8 and sz > 0 and sz <= 8 then
        memory.patch_float(address, sx * x)
        memory.patch_float(address + 4, sy * y)
        memory.patch_float(address + 8, sz * z)
    end
end

local function flash_colors()
    local base = segment_base(4)
    if not base then return end
    if base ~= light_base then
        -- verify mario's original blue and red lights before claiming this segment.
        if memory.read_u32(base) ~= 0x00007f00 or memory.read_u32(base + 8) ~= 0x0000ff00
            or memory.read_u32(base + 0x18) ~= 0x7f000000 or memory.read_u32(base + 0x20) ~= 0xff000000 then
            return
        end
        light_base = base
    end
    local palette = palettes[math.floor(tick / color_interval) % #palettes + 1]
    for group, rgb in ipairs(palette) do
        local light = base + (group - 1) * 0x18
        local r, g, b = bit32.rshift(rgb, 16), bit32.band(bit32.rshift(rgb, 8), 0xff), bit32.band(rgb, 0xff)
        local ambient = math.floor(r / 2) * 0x1000000 + math.floor(g / 2) * 0x10000 + math.floor(b / 2) * 0x100
        memory.patch_u32(light, ambient)
        memory.patch_u32(light + 4, ambient)
        memory.patch_u32(light + 8, rgb * 0x100)
        memory.patch_u32(light + 12, rgb * 0x100)
    end
end

local function distort_pose(mario, airborne)
    local animation = memory.read_u32(mario + gfx_animation)
    local dma = memory.read_u32(mario_state + 0xa0)
    if not in_ram(animation, 0x18) or not in_ram(dma, 12) or memory.read_u32(dma + 8) ~= animation then return end

    local size = memory.read_u32(animation + 0x14)
    if size < 0x30 or size > 0x6000 or not in_ram(animation, size) then return end
    local values = ram_start + memory.read_u32(animation + 0x0c)
    local indices = ram_start + memory.read_u32(animation + 0x10)
    local last = animation + size
    if values < animation + 0x18 or values >= last or values % 2 ~= 0
        or indices < animation + 0x18 or indices >= last or indices % 2 ~= 0 or indices == values then return end
    local index_limit = indices < values and values or last
    local value_limit = values < indices and indices or last
    if indices + 12 > index_limit then return end

    local id = memory.read_u16(mario + gfx_anim_id)
    if animation_address ~= animation or animation_id ~= id then
        animation_address, animation_id, original_angles = animation, id, {}
    end
    local roots = {}
    for i = 0, 2 do
        local address = indices + i * 4
        local count, start = memory.read_u16(address), memory.read_u16(address + 2)
        roots[i + 1] = {start, start + count}
    end

    local frame = math.max(0, memory.read_s16(mario + gfx_frame))
    local strength = airborne and 0x4300 or 0x2300
    local phase = airborne and math.floor(tick / 5) * 1.1 or tick / 9
    local written = {}
    for order, track in ipairs(rotation_tracks) do
        local address = indices + track * 4
        if address + 4 <= index_limit then
            local count, start = memory.read_u16(address), memory.read_u16(address + 2)
            if count > 0 and values + 2 * (start + count) <= value_limit then
                local twist = math.floor(math.sin(phase + order * 1.9) * strength)
                for ahead = 0, 2 do
                    local index = start + math.min(count - 1, frame + ahead)
                    local sample = values + 2 * index
                    local root_sample = false
                    for _, root in ipairs(roots) do
                        if index >= root[1] and index < root[2] then root_sample = true end
                    end
                    if not root_sample and not written[sample] then
                        local original = original_angles[sample] or memory.read_s16(sample)
                        original_angles[sample] = original
                        memory.patch_u16(sample, (original + twist) % 65536)
                        written[sample] = true
                    end
                end
            end
        end
    end
end

local function find_bowser(behavior)
    if bowser and is_object(bowser) and memory.read_u32(bowser + 0x20c) == behavior then return bowser end
    for i = 0, object_count - 1 do
        local object = object_pool + i * object_size
        if memory.read_u32(object + 0x20c) == behavior and is_object(object) then return object end
    end
end

local function distort_bowser()
    if memory.read_u16(level_number) ~= final_bowser_level then
        bowser, bowser_tick = nil, 0
        return
    end
    local base = segment_base(0x13)
    if not base or not in_ram(base + 0x1850, 8) then return end
    local behavior = base + 0x1850
    if memory.read_u32(behavior) ~= 0x00040000 or memory.read_u32(behavior + 4) ~= 0x110124c9 then return end
    local target = find_bowser(behavior)
    if target ~= bowser then bowser, bowser_tick = target, 0 end
    if not target then return end
    bowser_tick = bowser_tick + 1

    stretch_model(target, 1.25, 0.16, 1.25)
    local y = memory.read_original_float(target + gfx_y)
    if y > -20000 and y < 20000 then
        local rise = 0.5 - 0.5 * math.cos(bowser_tick * math.pi / 80)
        memory.patch_float(target + gfx_y, y + 320 * rise)
    end
end

event.onframe(function()
    tick = tick + 1
    local mario = memory.read_u32(mario_state + 0x88)
    if is_object(mario) then
        local airborne = bit32.band(memory.read_u32(mario_state + 0x0c), 0x800) ~= 0
        local wave = math.sin(tick / (airborne and 4 or 10))
        stretch_model(mario, 1.35 + 0.32 * wave, airborne and 0.95 - 0.60 * wave or 0.82 - 0.28 * wave,
            1.10 - 0.22 * wave)
        distort_pose(mario, airborne)
        if mario_colors then flash_colors() end
    end
    distort_bowser()
end)

event.onloadstate(function()
    tick, light_base, bowser, bowser_tick = 0, nil, nil, 0
    animation_id, animation_address, original_angles = nil, nil, nil
end)
print("model distortion active: mario and final bowser")
