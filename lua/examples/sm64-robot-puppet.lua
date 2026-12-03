-- sm64 us vanilla or compatible extended rom. edit these settings, then restart the script.
local limb_gap = 100          -- 0 to 200 percent. 0 leaves the joints alone.
local walk_speed = 5         -- 0 disables the run replacement. 1 to 8 walking frames per game frame.
local broken_jumps = true    -- true or false.
local boing_mario = true     -- true or false.
local robot_music = true     -- true or false.
local robot_pause = true     -- true or false.
local robot_red_coin = true  -- true or false.
local robot_semitones = -5   -- -12 to 12 relative to the sample's reference note.
local buzz_depth = 65        -- 0 to 95 percent amplitude modulation.
local object_pull = 100      -- 0 to 150 percent. 0 disables the render pull and tilt.

local instructions = {
    scene_begin = {pc = 0x8027e130, word = 0x27bdffc8},
    mario_pose = {pc = 0x8027d8fc, word = 0x3c0e8034, stack_register = 29, object_slot = 0x70},
    scene_end = {pc = 0x8027b408, word = 0x3c198034},
    audio_mix = {pc = 0x8031e2bc, word = 0x0c0c666e},
    play_sound = {pc = 0x8031eb00, word = 0x3c068033},
}
local boing_route = {
    sound = 0x38728081, -- SOUND_GENERAL_BOING3 with discrete playback and fixed pitch
    sound_register = 4, position_register = 5,
    global_banks = {[2] = true}, mario_banks = {[0] = true, [1] = true},
    mario_pointer = 0x8033b1f8, sound_position = 0x54, discrete_flag = 0x80,
}
local robot_routes = {
    music_players = {[0] = true, [1] = true},
    sfx_player = 2, menu_channel = 7,
    pause_sounds = {[2] = true, [3] = true},
    red_coin_first = 0x28, red_coin_last = 0x2f,
}

local ram_end = 0x80000000 + emu.ram_size()
local mario_state, area_tick = 0x8033b170, 0x8032df08
local object_pool, object_size, object_count = 0x8033d488, 0x260, 240
local render_frame = 0x8033c37a
local walking_id, running_id = 0x48, 0x72
local audio_players, audio_channels, audio_layers = 0x80222618, 0x802229d8, 0x802241d8
local jump_animations = {
    [0x04]=true, [0x13]=true, [0x14]=true, [0x41]=true, [0x4a]=true,
    [0x4c]=true, [0x4d]=true, [0x50]=true, [0x56]=true, [0xbf]=true,
    [0xc1]=true, [0xcb]=true, [0xcc]=true,
}
local jump_poses = {0, 2, 5, 1, 4, 7, 2, 6}
local model, previous_position, phase_id, phase_tick, phase
local shifted = {}
local audio_tick = 0

assert(type(event.oninstruction) == "function", "robot puppet needs a kerneln64 build with lua instruction hooks")
-- verify the stock us startup and audio layout independently of the rom hash.
assert(memory.read_u32(0x80246000) == 0x3c088034 and memory.read_u32(0x80246020) == 0x21080008
    and memory.read_u32(0x8031e258) == 0x3c118022 and memory.read_u32(0x8031e278) == 0x26312618
    and memory.read_u32(instructions.play_sound.pc + 4) == 0x24c62f44,
    "robot puppet needs the stock sm64 us code layout in a vanilla or extended rom")
for name, hook in pairs(instructions) do
    assert(memory.read_u32(hook.pc) == hook.word, "robot puppet rom layout mismatch at " .. name)
end

local function setting(name, value, minimum, maximum)
    assert(type(value) == "number" and value >= minimum and value <= maximum and value % 1 == 0,
        name .. " must be an integer from " .. minimum .. " to " .. maximum)
end

setting("limb_gap", limb_gap, 0, 200)
setting("walk_speed", walk_speed, 0, 8)
setting("robot_semitones", robot_semitones, -12, 12)
setting("buzz_depth", buzz_depth, 0, 95)
setting("object_pull", object_pull, 0, 150)

local function in_ram(address, size)
    return address >= 0x80001000 and address <= ram_end - size and address % 4 == 0
end

local function in_pool(address, first, size, count)
    local offset = address - first
    return offset >= 0 and offset < size * count and offset % size == 0
end

local function mario_object()
    local mario = memory.read_u32(mario_state + 0x88)
    if in_pool(mario, object_pool, object_size, object_count) and memory.read_u16(mario) == 0x18
        and bit32.band(memory.read_u16(mario + 2), 1) ~= 0 then return mario end
end

local function detach_joints(root)
    if not in_ram(root, 0x18) or memory.read_u16(root) ~= 0x28 then return end
    local gap = limb_gap / 100
    local pending, seen, joints = {root}, {}, {}
    local count = 0
    while #pending > 0 and count < 1300 do
        local node = table.remove(pending)
        if in_ram(node, 0x20) and not seen[node] then
            seen[node] = true
            count = count + 1
            pending[#pending + 1] = memory.read_u32(node + 0x08) -- next sibling
            pending[#pending + 1] = memory.read_u32(node + 0x10) -- first child
            if memory.read_u16(node) == 0x19 then
                local x, y, z = memory.read_s16(node + 0x18), memory.read_s16(node + 0x1a),
                    memory.read_s16(node + 0x1c)
                local dx, dz
                if x == 87 and y == 0 and z == 0 then
                    dx, dz = 175, -150
                elseif (x == 67 or x == 68) and y == -10 and math.abs(z) == 79 then
                    dx, dz = 12, z > 0 and 142 or -142
                elseif x == 13 and y == -8 and math.abs(z) == 42 then
                    dx, dz = -78, z > 0 and 52 or -52
                end
                if dx then joints[#joints + 1] = {node=node, x=x+dx*gap, z=z+dz*gap} end
            end
        end
    end
    -- the shared mario graph has 16 variants of each of these five joints.
    if #pending ~= 0 or #joints ~= 80 then return end
    for _, joint in ipairs(joints) do
        memory.patch_u16(joint.node + 0x18, math.floor(joint.x))
        memory.patch_u16(joint.node + 0x1c, math.floor(joint.z))
    end
    model = root
end

local function replace_walk()
    local dma = memory.read_u32(mario_state + 0xa0)
    if not in_ram(dma, 12) then return end
    local anim_table = memory.read_u32(dma)
    if not in_ram(anim_table, 8 + 0xd1 * 8) or memory.read_u32(anim_table) ~= 0xd1
        or memory.read_u32(anim_table + 4) ~= 0x004ec000 then return end
    local walk = anim_table + 8 + walking_id * 8
    local run = anim_table + 8 + running_id * 8
    if memory.read_u32(walk) == 0x39d48 and memory.read_u32(walk + 4) == 0x14fe
        and memory.read_u32(run) == 0x53138 and memory.read_u32(run + 4) == 0x1222 then
        -- mario's existing dma buffer is sized for the largest entry in this table.
        memory.patch_u32(run, 0x39d48)
        memory.patch_u32(run + 4, 0x14fe)
    end
end

local function corrupt_pose()
    local hook = instructions.mario_pose
    local object_slot = emu.getregister("r" .. hook.stack_register) + hook.object_slot
    local mario = mario_object()
    if not mario or not in_ram(object_slot, 4) or memory.read_u32(object_slot) ~= mario then return end
    local anim = memory.read_u32(mario + 0x3c)
    local dma = memory.read_u32(mario_state + 0xa0)
    if not in_ram(anim, 0x18) or not in_ram(dma, 12) or memory.read_u32(dma + 8) ~= anim then return end
    local ending = memory.read_s16(anim + 8)
    local start = memory.read_s16(anim + 6)
    if start < 0 or ending <= start or ending > 300 then return end

    local id = memory.read_u16(mario + 0x38)
    local walk = walk_speed > 0 and id == running_id and memory.read_u32(dma + 4) == 0x525d48
    local jump = broken_jumps and jump_animations[id]
        and bit32.band(memory.read_u32(mario_state + 0x0c), 0x800) ~= 0
    if not walk and not jump then phase_id = nil; return end

    local tick = memory.read_u16(area_tick)
    if phase_id ~= id then
        phase_id, phase_tick, phase = id, tick, 0
    elseif phase_tick ~= tick then
        phase_tick, phase = tick, phase + 1
    end
    if walk then
        memory.patch_u16(render_frame, start + (phase * walk_speed) % (ending - start))
    else
        local early = math.max(1, math.min(18, ending - start - 1))
        local pose = math.floor(jump_poses[phase % #jump_poses + 1] * early / 7)
        memory.patch_u16(render_frame, math.min(ending - 1, start + pose))
    end
end

local function valid_position(value)
    return value > -32768 and value < 32768
end

local function pull_objects(mario)
    local mx, my, mz = memory.read_float(mario + 0x20), memory.read_float(mario + 0x24),
        memory.read_float(mario + 0x28)
    local area = memory.read_u8(mario + 0x18)
    local previous = previous_position
    if not valid_position(mx) or not valid_position(my) or not valid_position(mz) then
        previous_position = nil
        return
    end
    previous_position = {x=mx, y=my, z=mz, object=mario, area=area}
    if not previous or previous.object ~= mario or previous.area ~= area then return end
    local dx, dy, dz = mx - previous.x, my - previous.y, mz - previous.z
    local speed = math.sqrt(dx*dx + dy*dy + dz*dz)
    if speed < 0.5 or speed > 180 then return end
    local amount = math.min(1, speed / 28) * object_pull / 100
    for i = 0, object_count - 1 do
        local object = object_pool + i * object_size
        local flags = memory.read_u16(object + 2)
        if object ~= mario and bit32.band(flags, 0x11) == 1
            and memory.read_u16(object) == 0x18 and memory.read_u8(object + 0x18) == area
            and memory.read_u32(object + 0x14) ~= 0 and memory.read_u32(object + 0x50) == 0 then
            local x, z = memory.read_float(object + 0x20), memory.read_float(object + 0x28)
            if valid_position(x) and valid_position(z) then
                local vx, vz = mx - x, mz - z
                local distance = math.sqrt(vx*vx + vz*vz)
                if distance >= 30 and distance <= 3600 then
                    local pitch = memory.read_s16(object + 0x1a)
                    local roll = memory.read_s16(object + 0x1e)
                    shifted[#shifted + 1] = {object=object, x=x, z=z, pitch=pitch, roll=roll}
                    local pull = math.min(distance * 0.34, 270) * amount
                    memory.patch_float(object + 0x20, x + pull * vx / distance)
                    memory.patch_float(object + 0x28, z + pull * vz / distance)
                    if bit32.band(flags, 4) == 0 then
                        memory.patch_u16(object + 0x1a, (pitch + math.floor(0x1b00 * amount * vz / distance)) % 65536)
                        memory.patch_u16(object + 0x1e, (roll - math.floor(0x1b00 * amount * vx / distance)) % 65536)
                    end
                end
            end
        end
    end
end

local function begin_scene()
    local mario = mario_object()
    if not mario then previous_position, phase_id = nil, nil; return end
    local root = memory.read_u32(mario + 0x14)
    if limb_gap > 0 and root ~= model then detach_joints(root) end
    if object_pull > 0 then pull_objects(mario) end
end

local function end_scene()
    for _, info in ipairs(shifted) do
        local object = info.object
        memory.patch_float(object + 0x20, info.x)
        memory.patch_float(object + 0x28, info.z)
        memory.patch_u16(object + 0x1a, info.pitch)
        memory.patch_u16(object + 0x1e, info.roll)
    end
    shifted = {}
end

local pitch_ratio = 2^(robot_semitones / 12)
local function robot_layer(channel, layer, gate)
    if not in_pool(layer, audio_layers, 0x80, 52) or memory.read_u32(layer + 0x50) ~= channel
        or bit32.band(memory.read_u8(layer), 0xa0) ~= 0x80 then return end
    local note = memory.read_u32(layer + 0x44)
    if not in_ram(note, 0xc0) or memory.read_u32(note + 0x2c) ~= layer then return end

    local sound = memory.read_u32(layer + 0x4c)
    local tuning = in_ram(sound, 8) and memory.read_float(sound + 4) or 1
    if tuning > 0 and tuning <= 32 then
        memory.patch_float(layer + 0x34, math.max(0.02, math.min(3.9, tuning * pitch_ratio)))
    end
    local volume = memory.read_float(layer + 0x2c)
    if volume > 0 then memory.patch_float(layer + 0x2c, volume * gate) end
    if memory.read_u8(note + 0x74) ~= 0 then memory.patch_u8(note + 0x74, 0) end
    if memory.read_u8(note + 0x90) ~= 0 then memory.patch_u8(note + 0x90, 0) end
    if memory.read_float(note + 0x18) ~= 1 then memory.patch_float(note + 0x18, 1) end
    if memory.read_float(note + 0x1c) ~= 1 then memory.patch_float(note + 0x1c, 1) end
end

local function robot_mix()
    audio_tick = (audio_tick + 1) % 4
    local gate = audio_tick < 2 and 1 or 1 - buzz_depth / 100
    for index = 0, 2 do
        local player = audio_players + index * 0x140
        local music = robot_music and robot_routes.music_players[index]
        local menu = index == robot_routes.sfx_player and (robot_pause or robot_red_coin)
        if (music or menu) and bit32.band(memory.read_u8(player), 0x98) == 0x80 then
            local first, last = 0, 15
            if menu then first, last = robot_routes.menu_channel, robot_routes.menu_channel end
            for slot = first, last do
                local channel = memory.read_u32(player + 0x2c + 4 * slot)
                if in_pool(channel, audio_channels, 0xc0, 32) and memory.read_u32(channel + 0x40) == player
                    and bit32.band(memory.read_u8(channel), 0x80) ~= 0 then
                    local sound_id = menu and memory.read_u8(channel + 0x58) or nil
                    local enabled = music or (robot_pause and robot_routes.pause_sounds[sound_id])
                        or (robot_red_coin and sound_id and sound_id >= robot_routes.red_coin_first
                            and sound_id <= robot_routes.red_coin_last)
                    if enabled then
                        for track = 0, 3 do
                            robot_layer(channel, memory.read_u32(channel + 0x44 + 4 * track), gate)
                        end
                    end
                end
            end
        end
    end
end

local function reset()
    model, previous_position, phase_id, phase_tick, phase = nil, nil, nil, nil, nil
    shifted, audio_tick = {}, 0
    if walk_speed > 0 then replace_walk() end
end

local function route_boing_sound()
    local sound = emu.getregister("r" .. boing_route.sound_register)
    local bank = bit32.rshift(sound, 28)
    if boing_route.global_banks[bank] then return boing_route.sound end
    if not boing_route.mario_banks[bank] or bit32.band(sound, boing_route.discrete_flag) == 0 then return end
    local mario = memory.read_u32(boing_route.mario_pointer)
    local position = emu.getregister("r" .. boing_route.position_register)
    if in_ram(mario, boing_route.sound_position + 12) and position == mario + boing_route.sound_position then
        return boing_route.sound
    end
end

local function register(hook, callback, output_register)
    event.oninstruction(hook.pc, hook.word, callback, output_register)
end

reset()
event.onloadstate(reset)
if walk_speed > 0 then event.onframe(replace_walk) end
if limb_gap > 0 or object_pull > 0 then register(instructions.scene_begin, begin_scene) end
if object_pull > 0 then register(instructions.scene_end, end_scene) end
if walk_speed > 0 or broken_jumps then register(instructions.mario_pose, corrupt_pose) end
if robot_music or robot_pause or robot_red_coin then register(instructions.audio_mix, robot_mix) end
if boing_mario then register(instructions.play_sound, route_boing_sound, boing_route.sound_register) end
print("robot puppet active")
