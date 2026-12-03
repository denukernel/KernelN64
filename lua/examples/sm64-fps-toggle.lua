-- start at native cadence. press l+r to toggle motion interpolation.
assert(emu.set_frame_interpolation, "this script needs a kerneln64 build with frame interpolation")
assert(emu.set_frame_interpolation(false), "frame interpolation requires the kernel64gl graphics plugin")

local enabled = false
local held = false
local banner_frames = 120

local function combo_is_down()
    local buttons = joypad.get(1)
    return buttons.L and buttons.R
end

held = combo_is_down()
event.onloadstate(function()
    held = combo_is_down()
end)

event.onframe(function()
    local down = combo_is_down()
    if down and not held then
        enabled = not enabled
        assert(emu.set_frame_interpolation(enabled), "frame interpolation requires the kernel64gl graphics plugin")
        banner_frames = 90
    end
    held = down

    if banner_frames > 0 then
        banner_frames = banner_frames - 1
        local label = enabled and "60 fps mode (interpolated)" or "30 fps mode (native)"
        gui.text(10, 228, label .. "  l+r to toggle", enabled and 0x7dff9e or 0xffdc87)
    end
end)
