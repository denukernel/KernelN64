-- @mixin
local original_title
local payload_offset
local payload = "kernel mixin demo\0"

mixin.onrom(function(rom)
    original_title = rom.read(0x20, 20)
    rom.write(0x20, "KERNELN64 MIXIN DEMO")
    payload_offset = rom.append(payload, 16)
    assert(rom.read(payload_offset, #payload) == payload)
end)

mixin.onboot(function()
    print("original cartridge title:", original_title)
    print(string.format("demo data appended at cartridge offset 0x%08x", payload_offset))
    print("active cartridge sha-256:", emu.romhash())
end)
