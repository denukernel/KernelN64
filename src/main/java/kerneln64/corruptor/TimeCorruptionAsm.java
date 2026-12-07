package kerneln64.corruptor;

/** Bounded instruction changes for the stock enemy behaviors in the version 3 recipe. */
final class TimeCorruptionAsm {
    private TimeCorruptionAsm() {}

    static final String LEGACY_LUA = """
            if effects.asm then
                local enabled, problem = pcall(corruptor.set, "sm64_asm_variation", seed, intensity)
                if not enabled then
                    if not tostring(problem):find("No enum constant kerneln64.corruptor.Corruptor.Mode.SM64_ASM_VARIATION",
                            1, true) then error(problem) end
                    print("this kerneln64 build lacks the expanded asm hooks. gameplay instruction changes are still active.")
                end
            end
            """;

    static final String BEHAVIOR_LUA = """
            local function behavior_scale(key)
                local direction = random(key) < 0.5 and -1 or 1
                return 1 + direction * (0.45 + random(key + 127) * 0.35) * amount
            end

            local function apply_extra_asm()
                -- Goomba's original walk action keeps its own collision and state transitions.
                if read32(0x802ff72c) == 0x44813000 and read32(0x802ff730) == 0xc5e4015c then
                    patch_constant(0x802ff728, 0x3c0143fa, behavior_scale(4023))
                end
                if read32(0x802ff78c) == 0x44818000 and read32(0x802ff794) == 0xe530010c then
                    patch_constant(0x802ff780, 0x3c0141a0, behavior_scale(4951))
                end

                -- Bob-omb patrol, pursuit and turn speed. The original fuse and actions still run.
                if read32(0x802e6d14) == 0x44812000 and read32(0x802e6d1c) == 0xe70400b8 then
                    patch_constant(0x802e6d08, 0x3c0140a0, behavior_scale(5207))
                end
                if read32(0x802e6e00) == 0x44812000 and read32(0x802e6e08) == 0xe52400b8 then
                    patch_constant(0x802e6df4, 0x3c0141a0, behavior_scale(5431))
                end
                if read32(0x802e6d34) == 0x24080190 and read32(0x802e6d48) == 0x0c0b94fd then
                    local radius = math.floor(400 * behavior_scale(5999) + 0.5)
                    memory.patch_u32(0x802e6d34, 0x24080000 + radius)
                end
                if read32(0x802e6e54) == 0x0c0a79c5 and read32(0x802e6e58) == 0x24070800 then
                    local turn = math.floor(0x800 * behavior_scale(6141) + 0.5)
                    memory.patch_u32(0x802e6e58, 0x24070000 + turn)
                end
            end
            """;

    static final String PROFILE_LUA = """
            if effects.asm then
                -- Mix the seed independently of intensity. The first choice ensures a visible gameplay effect.
                local state = seed % 4294967296
                local function draw(count)
                    state = (1664525 * state + 1013904223) % 4294967296
                    return math.floor(state / 65536) % count + 1
                end

                local visible = {1, 2, 8, 64, 128}
                local remaining = {1, 2, 4, 8, 16, 32, 64, 128, 256, 512}
                local names = {
                    [1]="movement", [2]="camera", [4]="lakitu cutscenes", [8]="projection",
                    [16]="enemy behavior", [32]="interactions", [64]="animation",
                    [128]="models", [256]="random outcomes", [512]="goddard",
                }
                local first = visible[draw(#visible)]
                local mask, active = first, {names[first]}
                for index, flag in ipairs(remaining) do
                    if flag == first then table.remove(remaining, index); break end
                end
                local count = 1 + draw(3)
                for index = 1, count do
                    local flag = table.remove(remaining, draw(#remaining))
                    mask = mask + flag
                    active[#active + 1] = names[flag]
                end

                asm_choice = function(flag) return bit32.band(mask, flag) ~= 0 end
                if type(corruptor.asm_profile) == "function" then
                    corruptor.asm_profile(seed, intensity, mask)
                else
                    print("this kerneln64 build lacks seeded asm profiles. selected gameplay instruction changes are still active.")
                end
                print("asm seed " .. seed .. ": " .. table.concat(active, ", "))
            end
            """;

    static final String SCENE_LUA = """
            if effects.asm then
                local enabled, problem = pcall(corruptor.set, "sm64_scene_variation", seed, intensity)
                if not enabled then
                    if not tostring(problem):find("No enum constant kerneln64.corruptor.Corruptor.Mode.SM64_SCENE_VARIATION",
                            1, true) then error(problem) end
                    print("this kerneln64 build lacks the scene variation hooks. other asm changes are still active.")
                end
            end
            """;
}
