-- Live editor for four large-note commands in SM64 US extended sequence 03.
-- Hold L: D-pad left/right selects, up/down pitches; C-up/down changes length,
-- C-left toggles silence, and C-right resets the selected note.
local duration_step = 2 -- tatums per press, between 1 and 16

local rom = "5cd3a174dede8bd9dc1cac671a7a5459600db1dc6d2c556a09de11f1374bc5a0"
local player = 0x80222618
local sequence_size = 0x1410
local phrase = 0x0e17
local original = {
    {0x27, 0x25, 0x6d, 0xa6},
    {0x25, 0x3e, 0x61, 0xca},
    {0x27, 0x24, 0x71, 0xa3},
    {0x25, 0x3a, 0x66, 0xc2},
}

assert(emu.romhash() == rom, "phrase editor needs the verified SM64 US extended ROM")
assert(duration_step % 1 == 0 and duration_step >= 1 and duration_step <= 16,
    "duration_step must be an integer from 1 to 16")

local selected, previous = 1, {}
local edits = {}
local applied = {}

local function sequence_base()
    if bit32.band(memory.read_u8(player), 0x98) ~= 0x80 or memory.read_u8(player + 5) ~= 3 then
        return nil, "play sequence 03 in bob-omb battlefield"
    end
    local base = memory.read_u32(player + 0x14)
    if base < 0x80000000 or base > 0x80000000 + emu.ram_size() - sequence_size then
        return nil, "waiting for a valid sequence buffer"
    end
    -- The active sequence must contain the verified layer launch and next note.
    if memory.read_u32(base + 0x273) ~= 0x900e1791 or memory.read_u32(base + 0xe27) ~= 0x640d681b then
        return nil, "sequence 03 layout mismatch"
    end
    local previous_bytes = applied[base]
    for index, note in ipairs(original) do
        local offset = base + phrase + (index - 1) * 4
        for byte = 1, 4 do
            local value = memory.read_u8(offset + byte - 1)
            if value ~= note[byte] and (not previous_bytes or value ~= previous_bytes[index][byte]) then
                return nil, "sequence 03 phrase bytes mismatch"
            end
        end
    end
    return base
end

local function apply(base)
    local written = applied[base] or {}
    for index, original_note in ipairs(original) do
        local note = edits[index] or original_note
        local address = base + phrase + (index - 1) * 4
        for byte = 1, 3 do
            if memory.read_u8(address + byte - 1) ~= note[byte] then
                memory.patch_u8(address + byte - 1, note[byte])
            end
        end
        written[index] = note
    end
    applied[base] = written
end

local function pressed(keys, name)
    return keys.L and keys[name] and not (previous.L and previous[name])
end

local function edit(keys)
    local move = (pressed(keys, "Right") and 1 or 0) - (pressed(keys, "Left") and 1 or 0)
    selected = (selected - 1 + move) % #original + 1
    if pressed(keys, "CRight") then
        edits[selected] = nil
        return true
    end
    local pitch = (pressed(keys, "Up") and 1 or 0) - (pressed(keys, "Down") and 1 or 0)
    local length = (pressed(keys, "CUp") and 1 or 0) - (pressed(keys, "CDown") and 1 or 0)
    local silence = pressed(keys, "CLeft")
    if pitch == 0 and length == 0 and not silence then return false end
    local note = edits[selected] or original[selected]
    local velocity = note[3]
    if silence then velocity = velocity == 0 and original[selected][3] or 0 end
    edits[selected] = {
        math.max(0, math.min(63, note[1] + pitch)),
        math.max(1, math.min(127, note[2] + length * duration_step)),
        velocity,
    }
    return true
end

event.onframe(function()
    local keys = joypad.get(1)
    local base, status = sequence_base()
    gui.rect(4, 5, 312, 51, 0x8ce3ff)
    gui.text(10, 17, "m64 phrase editor | sequence 03", 0x8ce3ff)
    if base then
        local changed = edit(keys)
        if changed or next(edits) or applied[base] then apply(base) end
        for index, original_note in ipairs(original) do
            local note = edits[index] or original_note
            local color = selected == index and 0xffdc87 or 0xffffff
            gui.text(10 + (index - 1) * 76, 30,
                string.format("%d: %02x / %d%s", index, note[1], note[2], note[3] == 0 and " m" or ""), color)
        end
        gui.text(10, 46, "hold L + d-pad / c-up down / c-left right")
    else
        gui.text(10, 32, status)
    end
    previous = keys
end)

event.onloadstate(function()
    selected, previous, edits, applied = 1, {}, {}, {}
end)
