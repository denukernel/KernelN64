package kerneln64.corruptor;

/** Version 6 selects guarded MIPS immediate edits within the three supplied RTCV domains. */
final class TimeCorruptionVmd {
    private TimeCorruptionVmd() {}

    static final String LUA = """
            -- RTCV VMD ranges are physical RDRAM byte offsets with exclusive ends.
            -- Sites below use the corresponding KSEG0 CPU addresses.
            local vmd_ranges = {
                {0x0016f000, 0x001a72f8},
                {0x00246000, 0x0032b258},
                {0x00378800, 0x00385f88},
            }
            local vmd_names = {[0]="all three parts", "goddard", "main game", "engine"}
            assert(vmd_names[asm_domain], "choose an asm domain from 0 to 3")

            -- CPU address, original word, bounded replacement immediate, check address and word.
            -- Only these operands are varied. Opcodes, registers, and control flow stay fixed.
            local vmd_sites = {
                -- Goddard's picked-joint spring and release stiffness on the title screen.
                {0x8018e6fc, 0x3c01bfd0, 0xbfc2, 0xbfd4, 0x8018e700, 0x44819800},
                {0x8018e720, 0x3c01bfd0, 0xbfc2, 0xbfd4, 0x8018e724, 0x44818800},
                {0x8018e744, 0x3c01bfd0, 0xbfc2, 0xbfd4, 0x8018e748, 0x44815800},
                {0x8018e79c, 0x3c013fe0, 0x3fd8, 0x3fe4, 0x8018e7a0, 0x44814800},
                {0x8018e7d4, 0x3c013fe0, 0x3fd8, 0x3fe4, 0x8018e7d8, 0x44819800},
                {0x8018e80c, 0x3c013fe0, 0x3fd8, 0x3fe4, 0x8018e810, 0x44813800},

                -- Regular and slow-surface walking, jumps, and a guarded gravity term.
                {0x80265270, 0x3c0141c0, 0x4150, 0x41d0, 0x80265274, 0x44812000},
                {0x80265280, 0x3c014200, 0x4190, 0x4204, 0x80265284, 0x44813000},
                {0x80252734, 0x3c054228, 0x41e8, 0x4270, 0x80252738, 0x0c0948f2},
                {0x802527f8, 0x3c054228, 0x41e8, 0x4270, 0x802527fc, 0x0c0948f2},
                {0x80253004, 0x3c0141a0, 0x4100, 0x41e0, 0x80253008, 0x44815000},
                {0x80256688, 0x3c013f80, 0x3f40, 0x3fc0, 0x8025668c, 0x44815000},
                -- Bob-omb and Goomba movement and pursuit.
                {0x802e6d08, 0x3c0140a0, 0x4000, 0x4110, 0x802e6d1c, 0xe70400b8},
                {0x802e6df4, 0x3c0141a0, 0x4130, 0x41f0, 0x802e6e08, 0xe52400b8},
                {0x802e6d34, 0x24080190, 275, 650, 0x802e6d48, 0x0c0b94fd},
                {0x802e6d64, 0x24062000, 0x1200, 0x2c00, 0x802e6d6c, 0x0c0b9574},
                {0x802e6e58, 0x24070800, 0x0450, 0x0bb0, 0x802e6e54, 0x0c0a79c5},
                {0x802ff728, 0x3c0143fa, 0x43af, 0x442f, 0x802ff730, 0xc5e4015c},
                {0x802ff780, 0x3c0141a0, 0x4140, 0x41f0, 0x802ff794, 0xe530010c},
                -- Established camera FOV assignments. Angles stay within 36–60 degrees.
                {0x8029a650, 0x3c014234, 0x4210, 0x4270, 0x8029a65c, 0xe424c5a4},
                {0x8029a7f4, 0x3c014234, 0x4210, 0x4270, 0x8029a800, 0xe430c5a4},

                -- Bias random_sign without changing its two possible results or the RNG state.
                {0x80383d2c, 0x28417fff, 0x4800, 0x7f00, 0x80383d24, 0x0c0e0eec},
                -- Quantize only the graphical pitch/yaw/roll copied from the object's world angles.
                {0x80383d8c, 0x31cfffff, 0, 0, 0x80383d90, 0xa48f001a, {0xff00, 0xfe00, 0xfc00, 0xf800}},
                {0x80383d98, 0x3319ffff, 0, 0, 0x80383d9c, 0xa499001c, {0xff00, 0xfe00, 0xfc00, 0xf800}},
                {0x80383da4, 0x3109ffff, 0, 0, 0x80383da8, 0xa489001e, {0xff00, 0xfe00, 0xfc00, 0xf800}},
            }

            local function domain_for(address)
                local offset = address - 0x80000000
                if offset % 4 ~= 0 then return nil end
                for domain, range in ipairs(vmd_ranges) do
                    if offset >= range[1] and offset + 4 <= range[2] then return domain end
                end
            end

            local function matches_vmd_site(site)
                if read32(site[5]) ~= site[6] then return false end
                if site.domain == 1 then
                    return read32(0x8018e660) == 0x27bdff38 and read32(0x8018e664) == 0xafbf0034
                        and read32(0x8018e700) == 0x44819800
                end
                return read32(0x80246000) == 0x3c088034 and read32(0x80246020) == 0x21080008
            end

            local vmd_plan, vmd_reported
            reset_asm = function() vmd_plan, vmd_reported = nil, false end
            asm_choice = function(flag) return effects.asm and flag == 16 end

            local function apply_extra_asm()
                if not vmd_plan then
                    local eligible = {}
                    for _, site in ipairs(vmd_sites) do
                        local domain = domain_for(site[1])
                        if domain and (asm_domain == 0 or asm_domain == domain) then
                            site.domain = domain
                            if read32(site[1]) == site[2] and matches_vmd_site(site) then
                                eligible[#eligible + 1] = site
                            end
                        end
                    end
                    if #eligible == 0 then
                        if not vmd_reported then
                            local message = asm_domain == 1 and "waiting for the goddard title screen"
                                or "no verified instructions are loaded in this domain"
                            print("vmd asm: " .. message)
                            vmd_reported = true
                        end
                        return
                    end

                    -- A seed ranks complete words. Higher intensity extends the same ranked prefix.
                    table.sort(eligible, function(a, b)
                        local left, right = random(a[1] - 0x80000000), random(b[1] - 0x80000000)
                        if left == right then return a[1] < b[1] end
                        return left < right
                    end)
                    local count = math.ceil(#eligible * intensity / 100)
                    vmd_plan = {}
                    for index = 1, count do
                        local site = eligible[index]
                        local original = site[2] % 65536
                        local variation = random(site[1] - 0x7ffff1ff)
                        local choices = site[7]
                        local replacement = choices and choices[1 + math.floor(variation * #choices)]
                            or site[3] + math.floor(variation * (site[4] - site[3] + 1))
                        if replacement == original then
                            replacement = replacement == site[4] and replacement - 1 or replacement + 1
                        end
                        vmd_plan[index] = {site, site[2] - original + replacement}
                    end
                    print("vmd asm: " .. count .. " of " .. #eligible .. " verified words in " .. vmd_names[asm_domain])
                end
                -- The overlay may unload and reload. Apply only when the original instruction is present.
                for _, edit in ipairs(vmd_plan) do
                    local site = edit[1]
                    if read32(site[1]) == site[2] and matches_vmd_site(site) then
                        memory.patch_u32(site[1], edit[2])
                    end
                end
            end
            """;
}
