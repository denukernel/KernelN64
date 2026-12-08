# Kernel Time Corruptor

Open **Tools > Kernel Time Corruptor** and select **rom / rdram fast3d and m64**.
These asset effects use the original 24 MiB SM64 US extended ROM with SHA-256
`5cd3a174dede8bd9dc1cac671a7a5459600db1dc6d2c556a09de11f1374bc5a0`.
Other ROM layouts are rejected rather than patched using guessed addresses.

The data tab uses the generator seed and intensity. It does not need a baseline
savestate. Existing Lua previews, stash history and stockpiles remain on the
**rdram savestate effects** tab; the data effects are not stockpile recipes.

- **rom (24 mb extended)** patches a temporary decoded copy and cold restarts
  the game. The ROM file is never written. **go back to original** restarts with
  the pristine decoded image, including after a stopped corruption session.
- **rdram** applies matching data when its level, Mario segment or music sequence
  is resident. Selected songs are also handled when they load later. It does not
  restart the game. Undo restores matching owned allocations; recycled or modified
  allocations are left alone to avoid overwriting unrelated game data.

Fast3D modes include rainbow world (spatial rainbow vertex colors with lighting disabled), faceless Mario (flat UVs across Mario and level meshes),
UV randomization, vertex jitter and triangle shuffle. Collision is unchanged.
Intensity controls the proportion of eligible commands or vertices affected.
Faceless mode flattens eligible UVs and replaces the yellow button texture
with overalls blue across all three Mario detail levels. Terrain coordinates
shift with Mario position. Water uses the game clock so movement resumes
at the current phase after the camera returns. Both effects run in Kernel64GL
and the shared glN64j and Direct3D 11 decoder in ROM and RDRAM modes.
Peach uses vertex shading for her visible colors in both faceless presets.

**faceless mario (severity 2)** makes trees solid green triangles and hides
Bob-omb bodies and eyes. Signs, door panels, pipe tops and Cameraman Lakitu eyes use the
Metal Cap cave crystal texture with generated reflection coordinates. UV
animation affects pipes, the Lakitu shell, and the front lens on the camera
Lakitu holds. Water and river textures get small animated cross-shaped glints. Goombas use
vertex shading and the Chain Chomp eye overlay is hidden.

Static graphics traversal accepts 8-byte-aligned vertices, does not require a
triangle immediately after a load, and uses named Mario display-list ranges.
Triangle randomization tracks valid loaded cache entries across intervening
material commands and discards inherited cache assumptions after list calls.
The interface follows the main emulator appearance theme. The data tab exposes
seed and intensity directly and reports actual bytes written to loaded RDRAM
assets, or explicitly reports that it is waiting for a matching selected asset.

M64 modes include duration randomization, adjacent note position swaps, short notes
and randomized note lengths. Duration changes note timing; short notes and note
length change the release gate while preserving the note clock. Position swaps
use adjacent records with identical encodings and avoid branch destinations.
Select all music or choose multiple sequence IDs. Sequence 00, the sound effects
command player, is always excluded. Unsupported or ambiguous scripts stay unchanged.
Instrument banks, interpreter code, command widths and control-flow operands are
preserved. These restrictions reduce audio thread failure risks but are not a
guarantee that every combination has been gameplay tested.
