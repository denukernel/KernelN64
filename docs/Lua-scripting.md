# lua scripting

open a game, then choose **tools > lua scripting**. add one or more `.lua` files,
or create scripts in the editor, then choose **run all / restart**. the list shows
each script and its status. selecting a script opens its editor, output and
errors. **clear selected log** affects only that script.

press **ctrl+space** to complete lua library functions, kerneln64 api calls,
and named functions declared in the open script. the selected item shows its
arguments. use the arrow keys and **enter** or **tab** to insert the call.
inside an existing call, **ctrl+space** can show its argument signature.

the editor shows line numbers and checks lua syntax as you type. it marks the
first line reported by the parser in red and shows the explanation in
**errors**. click a source location in **errors**, or press enter on that line,
to jump to it.

uncaught runtime errors show the lua call stack. clicking a frame from a mod
module or an older version of the script opens the source from that run in a
read-only viewer.

with a linker map selected under **settings > rom maps**, hover over a
hexadecimal address such as `0x80246000` for two seconds to see the function
name, offset, and object file. addresses without a matching symbol show
**unknown address**.

with an sm64 rom loaded, the same hover can identify packed sound arguments
without a map. it shows the sound name, bank, id, priority, and playback flags.
for example, `0x38728081` is a variant of `SOUND_GENERAL_BOING3` with discrete
playback and fixed pitch.

**run / restart selected** starts the selected editor text and uses the order
shown in the list for frame callbacks and overlapping controller overrides.
**stop selected** releases only that script's overrides, patches and other
resources. the group controls still act on every script.

for a running standalone file opened with **add files...**, save changes in
your external editor to reload that script automatically. the lua window can
stay closed. reload runs the old session cleanup and starts fresh lua globals
and hooks in the same list position without restarting the rom. syntax errors
appear in **errors** while the last running version stays active. as with a
manual restart, an error while executing the new script stops that session.

unsaved changes in the built-in editor stay in the editor. use **run / restart
selected** to apply that draft. automatic reload follows the running file
version, so it resumes after you save the draft and run it from disk. mod
folders, boot copies and saved groups keep their existing loading behavior.

scripts have independent lua globals, callbacks and execution budgets. a script
error or `emu.stop()` stops only that script; the other scripts keep running.
**stop all** releases every script controller override and temporary memory patch. closing the editor keeps
scripts running, and reopening it restores the workspace. ending a rom stops
its script sessions.

## run scripts and mods on rom boot

with the rom open, select a script or mod folder entry and check **run on rom
boot**. kerneln64 starts a fresh lua session after the first video interrupt
using the game's configured timing, or after an earlier savestate restore.
this gives the game time to load code into ram before startup scripts inspect it.
boot entries run in the order they were enabled each time this exact rom boots,
including after **restart** and after reopening the emulator.

When **ROM mode** applies a corruption, `sm64-display-list-severity.lua`
starts on the new guest if it was running or registered to run on boot for
the previous image. A running copy keeps its current script text and settings.

the boot list saves the editor text at the time you enable the option. choose
**update boot copy** to save later edits. for a mod, each boot reloads helpers
and assets from its original folder. the entry script uses the saved editor
text, and the errors tab reports an unavailable mod folder.

**stop selected** and **stop all** affect the current sessions. uncheck **run on
rom boot** to disable a future launch. removing a registered script from the
current rom workspace also clears its boot entry. boot lists are local under
`lua/boot` and match the normalized rom sha-256.

## saved script groups

**save group** stores the current script names, source text and list order in a
`.luagroup` file, including unsaved editor text. **open group** stops the current
scripts and restores the saved list without executing it. **run saved group**
loads the selected group and starts its scripts together. **run all / restart**
restarts the current list together. groups do not store roms, savestates or file
paths, and must be explicitly opened or run.

up to 32 scripts can run together. each source is limited to 256k characters;
a saved group is limited to 1m source characters and 8 mib on disk. finished
script logs are bounded and retained for the most recent 64 sessions. these
limits do not grant scripts filesystem access.

callbacks, guest memory writes and controller overrides follow start order.
for overlapping controller fields, later scripts win; stopping one script
releases only its fields, allowing earlier scripts to control them again.
use compatible scripts together: guest ram and emulator pause state are shared.

LuaJ 3.0.1 provides lua 5.2-style syntax, tables, strings, math and `bit32`.
this emulator API uses callbacks rather than `emu.frameadvance()` loops from
other emulators. host files, process execution, Java access, dynamic loading
and Lua coroutines are unavailable to scripts. file open/save belongs to the
editor; guest save slots use the explicit API below.

## rom mixins

put `-- @mixin` on the first line of a script or mod folder entry and register
one or more `mixin.onrom(function(rom) ... end)` callbacks in the entry.
**run / restart selected** stages the callbacks against a temporary copy of
the original cartridge, then cold boots the result. an error during staging
leaves the current cartridge running. the file on disk stays untouched.

`mixin.onboot(function() ... end)` is optional. it runs once when video
initialization allows normal lua scripts to start. declare hooks and load
mod assets at the top level, and put live api calls inside the boot callback.
both phases share lua locals. `mod.require` and `mod.read_bin` are available in
both phases for mod folders. register `event.onframe`, instruction hooks and
other runtime callbacks during `onboot`.

within `onrom`, the cartridge uses zero-based offsets into the normalized
big-endian image.

| api | behavior |
| --- | --- |
| `rom.basehash()` | returns the original cartridge sha-256 for revision checks |
| `rom.size()` | returns the current staged size in bytes |
| `rom.read(offset, count)` | reads a binary lua string |
| `rom.write(offset, bytes)` | replaces existing bytes, with the first four format bytes protected |
| `rom.append(bytes [, alignment])` | appends binary data and returns its cartridge offset. alignment defaults to 16 and accepts powers of two from 4 through 4096 |

each transfer can contain up to 4 mib, with 16 mib total per mixin and up to
64 mib for an expanded cartridge. mixins stage in script order against the
same image, with later writes taking precedence. **stop selected** rebuilds
from the original with the remaining mixins and cold boots. **stop all**
boots the original and stops the lua list. reopening the rom or using the
emulator restart command clears applied mixins. run mixins explicitly after
editing. the automatic lua file reload and run-on-rom-boot options apply to
ordinary scripts. the emulator uses a separate save-chip directory under
`Save/mixins/<active-rom-hash>` so guest writes during a mixin run stay with
that image. use a savestate made with the same cartridge hash.

### injecting game content

compile or export assets for the target game and place the resulting `.bin`
files in the mod folder. check the exact base hash in `onrom`. use
`rom.write(offset, mod.read_bin(path))` to replace a cartridge region or use
`rom.append(mod.read_bin(path), alignment)` to add data and get its offset.
update the game data or code that loads the payload.

- for an object, install the model and behavior data, map them through the
  game segment or asset tables, then add a spawn record or call the game
  spawner from injected guest code.
- for a level, install the level script, geometry and collision data, then
  connect the level entry and warp records to those assets.
- for mario behavior such as ragdoll physics, link guest code for the target
  build and install it with a loader and a call site in the mario update
  path. lua runtime hooks can handle input and configuration at verified
  game addresses.

pointer encoding, relocations, compression and any required cartridge
checksum updates depend on the target build. the append result is a
cartridge offset. translate it through the target loader before using it
as a guest pointer. `lua/examples/rom-mixin-demo.lua` demonstrates cartridge
writes, an appended payload, and the boot callback without external assets.

## mod folders and binary assets

in **tools > lua scripting**, choose **add mod folder**, select the mod root,
then select the entry script. `actor.lua` is preselected when it exists at the
root. the console adds one document for the entry script. helper scripts run
when the entry script imports them.

```text
my_mod/
  actor.lua
  corruption/
    level_corruption.lua
    helpers.lua
  custom_model/
    custommodel.bin
    collision.bin
    sfx.bin
```

you can also choose `corruption/level_corruption.lua` as the entry. paths always
start at the selected mod root, even when the caller lives in a subfolder.
use the same spelling and case as the actual filenames.

```lua
local helpers = mod.require("corruption/helpers.lua")
local model = mod.read_bin("custom_model/custommodel.bin")

-- call with an address reserved and verified for the target rom.
local function install_model(address)
    for offset = 0, #model - 1, 4096 do
        mod.patch_bin(address + offset, "custom_model/custommodel.bin",
            offset, math.min(4096, #model - offset))
    end
end
```

- `mod.require(path)` loads a utf-8 `.lua` module once per run. it returns the
  module value or `true` if the module returns nothing. helper modules can
  return tables of functions or lua classes. circular imports raise an error.
- `mod.read_bin(path)` returns an immutable binary lua string, preserving zero
  bytes and byte order. `#data` gives the byte count.
- `mod.patch_bin(address, path [, offset [, count]])` copies bytes into guest
  rdram and returns the count. offsets start at zero. the default offset is
  zero and the default count is the remaining length. each call accepts up to
  4096 bytes. the usual 64 kib temporary write limit and stop cleanup apply.
- `mod.load_bin(address, path [, offset [, count]])` copies up to 64 kib into
  a guest allocation during an instruction callback. use it after the game
  allocates a buffer and before it consumes that buffer. the bytes belong to
  the game and remain valid after the script stops, like data read by a guest
  dma. use `mod.patch_bin` for changes that should be undone on stop.

the `mod` api is available to entries loaded through **add mod folder**. the
console snapshots `.lua` and `.bin` files when you add the folder, with a 4 mib
limit per binary and 16 mib total. reopen the folder to pick up disk edits to
helpers or assets. share the complete folder to preserve its dependencies.
`.luagroup` files are for standalone scripts and cannot save folder entries.

the game integration belongs to the entry script. use the target rom layout to
reserve guest ram, resolve model display list pointers, provide collision and
sound data in the format the game expects, and wire the data to an object. the
binary api copies bytes as supplied. use `event.onloadstate` to reinstall assets
when a restored state replaces the allocated data.

## corruptor

open **tools > kerneln64 corruptor** during gameplay to mix display list colors,
tile shifts, texture colors and glyph transforms. the seed repeats the selection
and effect for the same inputs. coverage is the percentage of eligible commands
or textures selected by that seed. glyph mode recognizes common small ia and hud
textures by format and dimensions, so similarly shaped game art can be affected.
live effects clear when you end, reopen or restart the rom.

```lua
corruptor.set("display_list", 42, 50)
corruptor.set("tile_shift", 42, 25)
corruptor.set("texture", 42, 70)
corruptor.set("font", 42)
```

`corruptor.set(mode, seed, coverage)` accepts signed 32-bit seeds and coverage
from 0 to 100. omitted coverage defaults to 100. pass 0 to release one mode,
or call `corruptor.clear()` to release all modes owned by the script. scripts
override manual settings for modes they control. stopping a script releases its
effects. use `memory.patch_*` for custom guest memory corruptions.

`corruptor.projection(options, seed)` configures the perspective projection
for this script. use `scale_x` and `scale_y` to change the projected size,
`offset_x` and `offset_y` to shift the view, and `jitter_x` and `jitter_y` for
a seeded shift per matrix address. offsets and jitter use normalized screen
coordinates. scales default to 1, offsets and jitter to 0, and each value
accepts -16 to 16. the optional signed 32-bit seed defaults to 0. pass
`nil` to release this projection. stopping the script or calling
`corruptor.clear()` also releases it.

## plugin task callbacks

`video.on_task(callback_or_nil)` and `audio.on_task(callback_or_nil)` run on the
emulation thread immediately before the active plugin processes a graphics or
audio rsp task. each callback receives `(data_address, data_size)`, the unsigned
32-bit fields from the rsp task header. the size can be zero, and the fields
come from the guest. validate the range and microcode format before using them
with `memory`. an audio task contains commands for the game audio microcode.
savestate operations must run outside these callbacks. pass `nil` to unregister.

`video.set_hall_of_mirrors(true|false|nil)` controls unpainted areas in Kernel64GL.
`true` keeps old pixels, `false` clears them to black, and `nil` releases the
override. it applies at the next frame boundary and returns whether Kernel64GL
is the active graphics plugin.

`video.set_vertex_lighting(enabled_or_nil)` overrides the lighting decision for
newly decoded vertices. `false` uses the unlit vertex path, `true` selects the
lit path, and `nil` restores the guest setting. to recreate the old bowser
rainbow glint, use `video.set_vertex_lighting(false)`. meshes that pack normals
in their color bytes will display those bytes as rgb.

`video.set_color(kind, rgb_or_nil)` replaces the rgb operand of matching rdp
color commands as the renderer decodes them. the kinds are `"primitive"`,
`"environment"`, `"fog"`, and `"blend"`. use a packed `0xRRGGBB` integer or
`nil` to release the override. the command retains its original alpha and the
guest display list stays intact. renderer overrides apply in kernel64gl,
gln64j, and direct3d 11.

settings changed inside `video.on_task` take effect for that task and carry
forward until changed or released. the last running script in group order
wins for each setting. stopping it releases its settings for subsequent tasks.

this example changes primitive and environment colors every eight frames.
edit the seed or interval and restart the script to change the pattern.

```lua
local seed = 42
local frames_per_color = 8
local last_step

local function reset()
    math.randomseed(seed)
    last_step = nil
end

reset()
event.onloadstate(reset)
video.on_task(function()
    local step = math.floor(emu.framecount() / frames_per_color)
    if step == last_step then return end
    last_step = step
    video.set_color("primitive", math.random(0, 0xffffff))
    video.set_color("environment", math.random(0, 0xffffff))
end)
```

## plugin data callbacks

graphics hooks run during synchronous rendering in kernel64gl, gln64j, and
direct3d 11. audio command hooks run in the shared audio hle decoder used by
azi audio and basic audio. pcm hooks run when either of those audio plugins
copies a buffer for playback. use task or frame callbacks for guest memory
access, controller reads, and savestate operations. plugin data callbacks
work with their arguments and lua state. pass `nil` in place of a callback to
remove it. scripts compose in group order and stopping one releases its hooks.

| registration | callback arguments | edits |
| --- | --- | --- |
| `video.on_command(kind, callback)` | `word, address, first_word` | return a replacement unsigned 32-bit second word or `nil`. use `"primitive"`, `"environment"`, `"fog"`, `"blend"`, or `"tile"`. colors use `0xRRGGBBAA`. tile callbacks can change the s and t shift fields, with load tile 7 excluded. |
| `video.on_vertices(callback)` | `vertices, address, lighting` | edit the vertex tables in place. fields are model-space `x, y, z`, texture `s, t`, and alpha `a`. unlit vertices expose `r, g, b`, while lit vertices expose `nx, ny, nz`. rgb and alpha use 0 to 1. generated texture coordinates can replace `s, t` during lighting. |
| `video.on_texture(callback)` | `pixels, width, height, format, size, crc` | edit the one-based, row-major table of unsigned `0xRRGGBBAA` pixels. dimensions include renderer padding. format and size are the n64 image format and texel-size codes. uploads larger than 65,536 pixels are skipped. |
| `audio.on_command(kind, callback)` | `operand, abi, address` | use `"mix"` for signed gain or `"resample"` for unsigned pitch, both in q1.15 units. return a replacement operand or `nil`. abi is 1, 2, or 3. pitch is limited by the remaining resampler buffer. |
| `audio.on_samples(callback)` | `samples, sample_rate, frames` | edit the one-based interleaved left/right table of signed 16-bit samples. each block contains up to 256 stereo frames at the guest playback rate, before host resampling or output volume. |

vertex, texture, and pcm callbacks can return `false` to discard their edits.
keep the original table length. invalid values stop the offending script and
discard its changes for that command or buffer block.

texture uploads are cached for the current callbacks. call
`video.invalidate_textures()` from a frame or task callback if your texture
effect changes. changing a texture callback or stopping its script also
invalidates its cached results.

## display list exclusion

`video.set_display_list_mode(address, mode_or_nil)` selects a mode for one
eight-byte-aligned list entry address in rdram. use the physical address,
or its kseg0 or kseg1 alias. use `"hide"` to suppress list geometry,
`"exclude"` to ignore the list invocation, `"normal"` to explicitly allow
it, or `nil` to remove the setting.

`video.on_display_list(callback_or_nil)` receives
`(physical_address, depth, kind)` before the renderer enters a list. depth
starts at zero. kinds are `"root"`, `"call"`, `"branch"`, and `"dma"`.
return `"hide"`, `"exclude"`, or `"normal"` to choose that mode for the entry, or
`nil` to keep the address setting. scripts are applied in group order.
a hidden list also hides its descendants, including tail branches.
returning to a caller restores the caller visibility.

hidden lists still execute their commands and preserve renderer state.
their rsp triangles and lines are excluded from rendering. rdp rectangles,
framebuffer clears, and game collision continue normally. this works with
kernel64gl, gln64j, and direct3d 11.

when a call, branch, or dma invocation is excluded, the renderer continues
with the command after it. the excluded list contributes neither draws nor
state changes, including any rdp rectangles it would have submitted. root
tasks use `"hide"` in place of `"exclude"` so they can still execute sync
commands.

to identify a list for an address rule, log its entries with
`print(string.format("%08x %d %s", address, depth, kind))` in a callback
and use the display list inspector to correlate the address with its geometry.

## instruction callbacks

`event.oninstruction(pc, word, callback, output_register)` runs a callback
before the instruction executes when both its aligned virtual RDRAM address
and its 32-bit instruction word match. check `emu.romhash()` before registering
addresses for a specific rom. the callback can read registers through
`emu.getregister`. with an output register from 1 to 31, returning a 32-bit
value replaces that register and returning `nil` leaves it alone. omit the
output register for a callback that only observes or patches memory.

a script can register up to 32 addresses. registering the same address
replaces that script's previous callback there. pass a `nil` callback to
unregister the address. callbacks run in script order and are released on stop.
run savestate operations from outside instruction callbacks.

## frame and lifecycle callbacks

```lua
print(emu.romname(), emu.romhash())
event.onframe(function(frame)
    if frame % 60 == 0 then print("vi", frame) end
end)
event.onloadstate(function() print("state loaded") end)
event.onstop(function() print("stopped") end)
```

one callback per event type per script is supported; registering another replaces
that script callback.
pass `nil` to unregister. frame callbacks run at a CPU boundary after the
observed video interrupt, not necessarily once per rendered game frame.
pausing suspends frame callbacks. loading a state queues `onloadstate` and
clears controller overrides; lua globals are host state and are not rewound.
callbacks and memory writes execute on the emulation thread.

`emu.framecount()`, `emu.romname()`, `emu.romhash()` and `emu.ram_size()` identify
the current guest. `emu.getregister("pc")` also accepts `hi`, `lo` and `r0` through
`r31`, returning their low 32 bits as unsigned numbers. `emu.pause()` pauses the
game; use f2 or run a script calling `emu.resume()` to continue. `emu.stop()` ends
only the calling script. scripts can be started while emulation is paused.

`emu.rombasehash()` reports the sha-256 of the original decoded rom before
kernel time corruptor applies temporary rom mode changes. use it for scripts
that support asset changes and verify the guest instructions or data they use.
`emu.romhash()` identifies the active image and is suitable for exact image checks.

`emu.set_frame_interpolation(true|false|nil)` controls motion interpolation
in the kernel64gl renderer and returns whether the selected graphics plugin
supports it. pass `nil` to release your script setting. the last script in
run order with a setting takes precedence. stopping the script releases its
setting. state loads clear frame history and preserve the mode.

run `lua/examples/sm64-fps-toggle.lua` and press l+r on controller one to
switch between native 30 fps and interpolated 60 fps in sm64 us. the mode
generates a motion-compensated image on the idle video interrupt after each
pair of rendered frames, adding one native frame of presentation latency.
the emulated cpu, input polling and game updates keep their original timing.
interpolation is suspended during fast-forward and for output sizes above
2,073,600 pixels. around newly revealed objects and unreliable motion matches,
the renderer uses pixels from the current frame to avoid translucent outlines.

## memory

* `memory.read_u8/u16/u32(address)` and `read_s8/s16/s32(address)`
* `memory.write_u8/u16/u32(address, value)`
* `memory.read_float(address)` and `write_float(address, value)`
* `memory.read_bytes(address, count)` returns a 1-based table, up to 4096 bytes
* `memory.patch_u8/u16/u32(address, value)` and `patch_float(address, value)`
* `memory.read_original_float(address)` reads the value beneath temporary patches

reads and writes are big-endian. use physical RDRAM addresses or directly mapped
KSEG0/KSEG1 addresses such as `0x80000000` and `0xA0000000`. devices and arbitrary
TLB translations are excluded. accesses must fit entirely in configured RDRAM.
integer writes accept signed or unsigned values that fit the access width.
code writes invalidate the interpreter cache. framebuffer accesses use the
existing graphics coherency hooks.

use `patch_*` for temporary effects. stopping, restarting or failing a script
releases its patches, even if its `onstop` callback fails. overlapping patches
are tracked per script: the last write wins, and removing one owner reveals the
remaining owner or original value. a newer game write is preserved instead
of restoring stale data. overlapping writes support mixed access widths, while
preserving complete game-written values. total tracked memory is limited to
64 kib. loading a state discards old
patch ownership before callbacks run. `read_original_float` lets audio effects
start from the underlying pitch table instead of another effect.

`write_*` now uses the same automatic cleanup as `patch_*`, including older
saved source and script groups. no script edits or source reload are required.
legacy `onstop` writes to owned bytes defer to this cleanup so they cannot bring
back a stopped overlapping effect. stop all invokes legacy callbacks in reverse
start order. stopping cannot undo game events,
positions or audio already queued as a consequence of a script.

these APIs work with sm64 and other games; game-specific RAM addresses depend
on the exact rom revision or mod. the bundled frame-watch example only reads
the first RDRAM word, without guessing any game layout.

### watches

```lua
memory.watch("first rdram word", 0x80000000, "u32", function(current, previous, vi)
    print(vi, previous, current)
end)
```

the **watches** tab shows the selected script's current and previous samples
for each label. use `u8`, `s8`, `u16`, `s16`, `u32`, `s32` or `float`. the optional
callback runs on a change in the stored bits. sampling runs before the script's
`onframe` callback and shares its execution budget. the first sample after
registration or a state load establishes a fresh baseline. watches update while
emulation advances. registering the same label replaces it, and
`memory.unwatch(label)` removes it. each script can have up to 32 watches.

### overlays

```lua
event.onframe(function(vi)
    gui.rect(6, 6, 96, 22, 0x88ddff)
    gui.text(12, 22, string.format("vi %d", vi))
    gui.line(6, 30, 102, 30, 0x88ddff)
end)
```

coordinates use a 320 × 240 space scaled to the emulator display area, with
the origin at the upper left. `gui.text(x, y, text, rgb)` uses a baseline for
`y`. `gui.line(x1, y1, x2, y2, rgb)` draws between two points, and
`gui.rect(x, y, width, height, rgb)` draws an outline. omit the rgb color for
white. each callback that draws replaces that script's previous drawing list,
up to 128 commands and 256 characters per text command. use `gui.clear()` to
clear it. drawings also clear on state load or script exit. the overlay is
visible in the focused emulator window, including while paused, on displays
that support translucent windows. screenshots and guest framebuffer captures
exclude the overlay.

## input and state slots

```lua
joypad.set({A=true, x=0, y=80}, 1)
print(joypad.get(1).A)
joypad.clear(1)
savestate.save(3)
-- savestate.load(3)
```

ports are 1-4. named buttons are `A`, `B`, `Z`, `Start`, `L`, `R`, `Up`, `Down`,
`Left`, `Right`, `CUp`, `CDown`, `CLeft`, `CRight`. axes `x` and `y` accept -128 to
127. a set replaces the previous override; unspecified controls retain physical
input. overrides persist until changed, cleared, state-loaded or script-stopped.
`joypad.get` returns composed input. raw controller-command plugins bypass this
standard libultra input path.

state slots are 1-10 and use the same readable per-rom folders as the menus.
save replaces that slot. at most two slot operations are allowed per callback.
loading a slot does not restart the lua VM. avoid unconditional state loads in
`onloadstate` if forward guest progress is desired.

### input recording and playback

call `movie.record()` to capture a starting state and begin recording. call
`movie.stop()` to finish, then `movie.play()` to restore the starting state and
replay its input. `movie.status()` reports the current status and
`movie.discard()` frees the recording. press escape on the game surface to
abort playback. for example, a script can use the video interrupt counter to
record a short segment and play it back automatically.

```lua
local start = emu.framecount()
local played = false
movie.record()
event.onframe(function(vi)
    if not played and vi - start >= 180 then
        played = true
        movie.stop()
        movie.play()
    end
end)
```

a recording stores the rom hash, starting state and ordered standard
controller polls, including their port and video interrupt offset. playback
applies the recorded input after lua overrides. playback ends when the last
poll is consumed and stops early if poll timing or order diverges. use the
same emulator settings and account for any scripts that alter emulation or
react to state loads. raw controller plugins are outside this input path.
one recording of up to 60,000 polls is retained in memory per script.
only one recording or playback is active at a time. loading another state
interrupts it. restarting or stopping the script discards its recording.

### practice checkpoints

```lua
local start = savestate.capture()
-- later, at a practice reset point:
-- savestate.restore(start)
-- savestate.release(start)
```

checkpoint handles belong to the calling script. `savestate.restore(handle)`
uses the standard state-load callback and clears controller overrides.
`savestate.release(handle)` frees a checkpoint and returns whether it existed.
numbered slots stay available independently. a script can keep four
checkpoints. checkpoint and movie start states together have a 32 mib limit
per script and a 96 mib process limit. script exit releases their memory.
checkpoint and movie state operations share the two-operation callback limit
with numbered slots.

## limits and examples

each `event.onframe` callback has an 8,000,000 lua instruction budget and a 500 ms
deadline for work such as ram scans and applying multiple corruptions. initialization
and other callbacks have a 100,000 instruction budget and a 150 ms deadline. deadlines
are checked between VM instructions. the script error log identifies which limit
was reached. save/load disk time is
excluded from that deadline. the stop button sets an instruction-hook flag,
so an infinite lua loop does not need another CPU command to stop. budget aborts
cannot be caught by lua `pcall`. an error or overrun stops only the script.
these checks bound VM execution, not every individual native library operation.

output is limited to 64 print calls per callback, 1024 characters per line and
500 retained entries. source is limited to 256k characters. the bundled runtime
is configured for emulator scripts rather than unrestricted host automation.

see `lua/examples/frame-watch.lua` and `lua/examples/input-pulse.lua`.

LuaJ source and API: https://github.com/luaj/luaj and
https://luaj.org/luaj/3.0/api/ . license: `licenses/LuaJ.txt`.

## sm64 presets

open a preset from `lua/examples` in **tools > lua scripting** and select
**run / restart** once the game has started. run one preset at a time, with
other cheats disabled. use **stop** before trying the next preset. to reset
gameplay effects, load a state made from the same rom. the extended main-test
state belongs to its original rom. these scripts never save or replace a
state slot.

| file | effect and controls |
| --- | --- |
| `sm64-audio-wobble.lua` | oscillating pitch for newly played notes, within 2.5 semitones |
| `sm64-audio-broken-scale.lua` | alternating bass/fifth with a crooked repeating scale |
| `sm64-music-tempo.lua` | current music cycles 72, 120, 180 and 240 bpm, every 240 VI callbacks |
| `sm64-m64-phrase-editor.lua` | live pitch, note length, and silence edits for four notes in bob-omb battlefield music |
| `sm64-alien-audio.lua` | eight alien distortions with adjustable sound-effect gain, including four slow randomized presets |
| `sm64-gfx-squash.lua` | cycles the guest squash/stretch model animation; movement and jumping are also affected |
| `sm64-model-distortion.lua` | twists mario’s animated joints, exaggerates the airborne pose, pulses clothing colors, and flattens and lifts bowser’s model in the final arena |
| `sm64-world-glitch.lua` | thin world projection, scrambled sky tiles and text, twisted animations, slow broken layer notes, and cannon-opening sounds |
| `sm64-robot-puppet.lua` | floating head and limbs, five-step walking poses during running, looping jump poses, robot audio, and objects that lean and slide toward mario |
| `sm64-blj-assist.lua` | manually start a long jump, then hold L + Z and steer backward; pulses A, preserving your stick and camera controls |

the phrase editor uses the verified sm64 us extended rom and waits for sequence
03. in bob-omb battlefield, hold L and use d-pad left/right to select a note,
d-pad up/down to change pitch, c-up/down to change length, c-left to toggle
silence, and c-right to reset the selected note. the overlay shows the encoded
pitch in hex and the length in tatums. controls also reach the game. edits
affect the next playback of the changed notes. stopping the script restores the
edited bytes, and loading a savestate clears the editor. it edits the loaded
sequence in ram and does not open or save `.m64` files.

release L or Z to disengage the blj assist. it activates only during long-jump,
long-jump landing and landing-stop actions. it does not force speed or teleport;
positioning, stairs or a low ceiling are still required. its A cadence targets
this 30 fps US game running at 60 VI/s. stopping or loading a state clears input.

`sm64-model-distortion.lua` uses the verified sm64 us extended layout. it edits
mario’s rotation samples and model scale, with a stronger effect when his
action is airborne. set `mario_colors = false` to turn off the color pulses,
or increase `color_interval` to slow them down. the bowser effect is scoped
to the final boss arena, level `0x22`, and moves the rendered model separately
from the physical object. stop the script to release its temporary patches.

`sm64-world-glitch.lua` supports the us retail rom and extensions that retain
its checked code layout. it squeezes
the 3d view horizontally with a drifting center. in areas with a supported
tiled skybox, the tiles scramble periodically. hud and dialog glyphs swap
between mixed letters and hash marks. music plays at 46–72 bpm and changes
individual notes in pitch, spacing, and stereo position. mario’s voice and
discrete movement sounds become the cannon cover opening sound. sound effects
default to 30% gain through `sfx_volume_percent`. stopping the script releases
its ram patches, sound callback, and projection. edit `play_sound` and
`cannon_route` to change the instruction guard and sound routing, or
`projection` to change the perspective squeeze and shift. restart to apply
these settings.

`sm64-robot-puppet.lua` supports the same us retail and compatible extended roms and needs a
kerneln64 build with `event.oninstruction`. edit the settings at the top and
restart to change the limb gaps, walking animation speed, jump loops,
boing replacement, robot pitch and buzz, or object pull. nearby 3d objects
slide and lean toward moving mario during scene rendering. render positions
return to their gameplay values after the draw. pause and all eight red-coin
chimes use the same fixed-pitch treatment as the music, with separate toggles.
mario voice and discrete mario action sounds use the `SOUND_GENERAL_BOING3`
sample.

the preset's `instructions` table defines the scene, pose, audio mix, and
sound request instruction points. `boing_route` defines which sound requests
to replace. `robot_routes` selects music players, the menu channel, and the
pause and red-coin sound ids.

in `sm64-alien-audio.lua`, change `local preset = 1` and restart the script to
switch between **1 broken orbit**, **2 gravity well**, **3 signal shred**, and
**4 mirror relay**. gravity well pulls the sound down and stretches the beat.
signal shred jumps rapidly between slow and fast passages. broken orbit sweeps
instruments through stereo, while mirror relay gives neighboring note layers
contrasting pitch shifts. music layers can move independently in pitch and
stereo, gain or lose emphasis, and play shorter or longer intervals between
notes. the song keeps using its current sequence and sound bank.

presets **5 sonar drift**, **6 deep freeze**, **7 broken beacon**, and
**8 drifting echo** keep the tempo below 100 bpm and stretch layer note spacing.
each note gets a chosen pitch, articulation, emphasis, and stereo position that
hold until the next note. the choices repeat from the same starting state and
inputs. deep freeze is the slowest preset.

these distortions are inspired by `A031C1AF DDDD` and use the verified sm64 us
extended audio layout. change `local sfx_volume_percent = 10` to any number
from 10 to 100 and restart the script. 100 uses the game mix gain. presets
1–8 apply fixed sound-effect transposes of **+7**, **−9**, **+12**, **−5**,
**+5**, **−12**, **+9**, and **−7** semitones, respectively. the gain boost
applies to music instruments. use stereo to hear the music pan movement.
stop the script to release the effects. already queued audio can finish
after stopping.

music presets modify pitch or tempo of the current song, not its sequence id.
tempo leaves the sound-effect player alone; pitch-table changes can also alter
pitched sound effects. held notes can finish at their previous pitch. percussion
can remain unchanged. do not mix these with pitch or tempo cheats.

audio presets use temporary patches so overlapping effects release correctly,
preserving newer game writes. state loads discard old ownership and recapture data.
the visual preset lets the guest finish unsquashing after stop. none of these
scripts writes ROM, pointers, executable instructions or save data.

the other presets above deliberately accept only the verified us extended main-test rom
(SHA-256 `5cd3a174dede8bd9dc1cac671a7a5459600db1dc6d2c556a09de11f1374bc5a0`).
a filename or regional title is insufficient evidence for compatible RAM offsets.
other builds need their own verified addresses and guard before enabling writes.

layout evidence: the matching US audio readers already used by the built-in
presets locate `gNoteFrequencies` at `0x80333994` and `gSequencePlayers` at
`0x80222618`, stride `0x140`, tempo offset `0x0a` (BPM times 48). `gMarioStates`
is at `0x8033b170`; action is offset `0x0c`, object pointer `0x88`, and squish timer
`0xb4`. types, actions and consumers are documented in the pinned
[n64decomp source](https://github.com/n64decomp/sm64/tree/9921382a68bb0c865e5e45eb594d9c64db59b1af):
`include/types.h`, `include/sm64.h`, `src/game/mario.c`,
`src/game/mario_actions_airborne.c`, `src/audio/data.c` and `src/audio/seqplayer.c`.

verification used an isolated copy of the required main test state: 180 VI for
each pitch, visual and idle blj preset, plus 780 VI for all four tempo stages.
nonzero synthesized audio changed for both pitch effects and music tempo. pitch
bytes restored on stop; every preset survived a main-state reload. framebuffer
inspection confirmed the squash effect. blj activation, A press/release cadence,
idle release and unchanged speed were checked while paused against the loaded
state; an actual staircase blj completion has not been verified. audio evidence
is synthesized PCM capture, not a subjective listening comparison.


legacy cleanup verification used unchanged older pitch scripts and an older
saved group from the main sm64 test state. overlapping pitch effects restored
all 128 frequency entries, including when one script stopped first. raw writes
without an onstop callback, script failures, failed onstop callbacks and budget
aborts also restored their changes. loading a state discarded earlier ownership;
newer guest-written values survived cleanup. these checks did not require a ROM
restart or replacement of the older script source.

## portable replays

use **export replay** in the lua console after the selected running script
calls `movie.stop()`. the `.k64movie` file contains an embedded savestate
with its sha-256, the rom hash, cpu core, ram size, plugin names, and ordered
controller polls. it includes checksums of rdram and cpu registers at periodic
poll checkpoints. embedded savestates can contain game progress.

run the script that will own playback, then use **import replay** and call
`movie.play()` from that script. for example, an on-frame callback can call it
when `movie.status() == "imported"`. match the original core, ram size and
plugins. playback reports the first mismatched checkpoint or controller poll
timing it detects. other scripts, cheats, and settings can affect guest state.
