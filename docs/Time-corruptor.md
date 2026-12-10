# Kernel Time Corruptor

Open **Tools > Kernel Time Corruptor** and select **ROM mode** for Fast3D and M64.
These asset effects use the original 24 MiB SM64 US extended ROM with SHA-256
`5cd3a174dede8bd9dc1cac671a7a5459600db1dc6d2c556a09de11f1374bc5a0`.
Other ROM layouts are rejected rather than patched using guessed addresses.

**ROM mode** uses the generator seed and intensity without a baseline savestate.
The main **RDRAM** tab contains Lua previews, stash history and stockpiles.

**apply and restart** patches a temporary decoded copy and cold restarts the
game. **go back to original** restarts with the pristine decoded image.

To combine modes, apply a ROM corruption, then open **RDRAM**, select
a baseline or replay a stockpile entry, and run the RDRAM effects. If an RDRAM
preview is already running, both **apply and restart** and **go back to original**
reload its baseline and start the same recipe with the same seed.
Clean SM64 US extended baselines and stockpile entries work with the active
ROM corruption.
When a clean baseline is restored, the corruptor reapplies ROM changes to
verified graphics segments and cached music already in RAM. An empty slot in
the corrupted session can load the matching clean ROM slot. A baseline saved
under a particular ROM corruption requires that same ROM image for manual
loading. During an automatic resume, the corruptor converts the active
preview baseline from the outgoing ROM settings to the new image.
With Full Remix and the RDRAM Sound Sequencer active together, Full Remix
still moves notes and jumps between phrases, while Sound Sequencer controls pitch.

Fast3D modes include rainbow world (spatial rainbow vertex colors with lighting disabled), faceless Mario (flat UVs across Mario and level meshes),
UV randomization, vertex jitter and triangle shuffle. Collision is unchanged.
Intensity controls the proportion of eligible commands or vertices affected.
Faceless mode flattens eligible UVs. Both faceless severity presets keep the
original button texture and use tiny texture scales at all three Mario detail
levels. Terrain coordinates
shift with Mario position. Water uses the game clock so movement resumes
at the current phase after the camera returns. Both effects run in Kernel64GL
and the shared glN64j and Direct3D 11 decoder in ROM mode.
Peach uses vertex shading for her visible colors in both faceless presets,
including the original pink dress and skin tones.

**faceless mario (tiny texture scale)** sets both scales in texture-on commands
from the indexed Mario and level display lists to the smallest nonzero fixed-point
value. Those commands reach `TextureCache.setTexture` through the normal graphics
path. This mode preserves vertex UVs.

**faceless mario (severity 2)** makes trees solid green triangles and hides
Bob-omb bodies and eyes. Signs, door panels, pipe tops and Cameraman Lakitu eyes use the
Metal Cap cave crystal texture with generated reflection coordinates. Door
panels, signs, and pipe tops retain the tint of their original materials.
Signs and pipe tops also retain their vertex shading under the reflections. UV
animation affects pipes, the Lakitu shell, and the front lens on the camera
Lakitu holds. Water and river textures get small animated cross-shaped glints. Goombas use
vertex shading on the faceless brown head and a rounded texture-free body.
The Chain Chomp eye overlay is hidden.

Static graphics traversal accepts 8-byte-aligned vertices, does not require a
triangle immediately after a load, and uses named Mario display-list ranges.
Triangle randomization tracks valid loaded cache entries across intervening
material commands and discards inherited cache assumptions after list calls.
The interface follows the main emulator appearance theme. **ROM mode** exposes
seed and intensity directly and reports the number of bytes changed on restart.

Check any combination of **m64 effects** and select all music or choose multiple
sequence IDs. Full remix jumps forward during playback between distant notes
in eligible melodic phrases, skipping at least 96 sequence ticks. It scatters
melodic pitches within the current instrument sample range, moves note starts
within pairs of timed events, and varies note lengths where the note carries a
release gate. Each moved pair keeps its combined duration and the original
tempo commands stay intact.
Playback jumps preserve the current layer's call stack and only skip notes and rests.
Short, ambiguous or unsupported phrases continue without a jump.

Duration changes note timing. Note position swaps adjacent compatible records.
Note length and short notes change the release gate. The effects apply in this
order when combined: full remix timing, duration, position, note length, short
notes. Full remix plans its playback jumps from the resulting sequence.
Sequence 00, the sound effects
command player, is always excluded. Unsupported or ambiguous scripts stay unchanged.
Instrument banks, interpreter code, command widths and control-flow operands are
preserved. These restrictions reduce audio thread failure risks but are not a
guarantee that every combination has been gameplay tested.
