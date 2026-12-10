# KernelN64 3.0

<img src="assets/kerneln64-icon-source.png" width="128" alt="KernelN64 K64 icon">

KernelN64 is a Nintendo 64 emulator for Windows based on Jario64. It uses an Eclipse-friendly Java core, GLN64j graphics, independent Kernel64GL shader graphics, experimental Direct3D 11 graphics, and Azimer HLE audio.

This is a **development preview**. Super Mario 64 and Mario Kart 64 are tested games in the **Good** tier. GameShark Pro 2.0 and 3.3 firmware ROMs are also tested, both in the **Okay** tier. All other games and firmware versions remain untested. No game ROMs, firmware ROMs, saves or game assets are included.

## Game Compatibility

| Game | Status | Testing coverage |
| --- | --- | --- |
| Super Mario 64 | Good | Has received the most local testing. |
| Mario Kart 64 | Good | The USA version was tested with GLN64j, Kernel64GL, and experimental Direct3D 11 using attract-mode race savestate replays, framebuffer comparisons, save and load checks, and ABI2 audio resampler checks. |
| GameShark Pro 2.0 firmware ROM | Okay | Standalone firmware support excludes physical pass-through cartridge behavior. |
| GameShark Pro 3.3 firmware ROM | Okay | Standalone firmware support excludes physical pass-through cartridge behavior. |
| All other games and firmware versions, including Zelda titles | Untested | Compatibility has not been verified. |

Tested does not mean fully compatible or verified through a complete playthrough. Results can vary by renderer, ROM revision, and scene. See the [GLN64j compatibility notes](docs/GLN64j-compatibility.md) for the Mario Kart 64 fixes and testing limits.

## Screenshots

The gameplay screenshots show specific scenes from the two tested games. See the compatibility table for testing coverage.

### Mario Kart 64

| Title Screen | Luigi Raceway |
| --- | --- |
| <img src="assets/screenshots/mario-kart-64-title.png" width="420" alt="Mario Kart 64 title screen"> | <img src="assets/screenshots/mario-kart-64-gameplay.png" width="420" alt="Mario racing on Luigi Raceway in Mario Kart 64"> |

### Super Mario 64

| Title Screen | Castle Grounds |
| --- | --- |
| <img src="assets/screenshots/super-mario-64-title.png" width="420" alt="Super Mario 64 title screen with Mario and the Press Start prompt"> | <img src="assets/screenshots/super-mario-64-castle-grounds.png" width="420" alt="Mario at the castle grounds with the HUD visible"> |
| **Tick Tock Clock** | **Chain Chomp** |
| <img src="assets/screenshots/super-mario-64-tick-tock-clock.png" width="420" alt="The Super Mario 64 pause menu in Tick Tock Clock"> | <img src="assets/screenshots/super-mario-64-chain-chomp.png" width="420" alt="Mario beside Chain Chomp in Bob-omb Battlefield"> |

### Emulator Tools

| Lua Scripting | Kernel64GL Settings | Savestate Slots |
| --- | --- | --- |
| <img src="assets/screenshots/lua-scripting.png" width="280" alt="KernelN64 Lua Scripting window with the script editor"> | <img src="assets/screenshots/kernel64gl-settings.png" width="280" alt="Kernel64GL Settings on the Gameplay tab"> | <img src="assets/screenshots/savestate-slots.png" width="280" alt="File menu showing numbered savestate slots with previews"> |

### Kernel Time Corruptor

| RDRAM Mode | ROM Mode |
| --- | --- |
| <img src="assets/screenshots/kernel-time-corruptor-rdram.png" width="420" alt="Kernel Time Corruptor RDRAM tab with the generator, savestate slots, stash history, and stockpile"> | <img src="assets/screenshots/kernel-time-corruptor-rom.png" width="420" alt="Kernel Time Corruptor ROM mode with Fast3D and instrument randomizers and the M64 sequence list"> |

### Debug Tools

<img width="1103" height="861" alt="KernelN64 debug tools" src="https://github.com/user-attachments/assets/8a40e579-8f28-4b53-b502-59de963caac6" />

### Firmware

<img width="1919" height="1028" alt="GameShark firmware running in KernelN64" src="https://github.com/user-attachments/assets/f4747a29-08bf-4d04-b4c5-c439f6f13ab8" />

## Features

* GLN64j, independent Kernel64GL, and experimental native Direct3D 11 graphics, with live graphics/audio/input plugin switching.
* HLE audio, configurable fast mode, controller mapping, and window settings.
* Savestates with numbered and named slots, file import and export, and rewind.
* GameShark cheats, SM64 presets, and address mapping for supported SM64 decomp builds with a matching ELF.
* CPU debugger, memory tools, and a guest kernel thread monitor with audio handshake diagnostics.
* Single-frame 3D scene export to OBJ, GLB, and VRML, with textures and vertex colors.
* MP4 gameplay recording, vertical YouTube Shorts presets, and a built-in editor for cutting sections from saved recordings.
* Recent ROMs and an EXE launcher for external tools.

## Tools and Settings

| Where to Find It | What It Does |
| --- | --- |
| **Tools > Lua Scripting...** | Edit scripts, load mod folders, save script groups, and run scripts on ROM boot. Input replays can be imported and exported. See the [Lua scripting guide](docs/Lua-scripting.md). |
| **Tools > KernelN64 Corruptor...** | Apply seeded display list, texture, and glyph effects during gameplay. See the [Lua corruptor controls](docs/Lua-scripting.md#corruptor). |
| **Tools > Kernel Time Corruptor...** | Use RDRAM previews with savestate baselines, stash history, and stockpiles. ROM mode applies Fast3D graphics, instrument, and M64 music effects to a temporary copy of the supported 24 MiB SM64 US extended ROM. **Go Back to Original** restores the original ROM. See the [Kernel Time Corruptor guide](docs/Time-corruptor.md). |
| **Tools > Memory Search...** | Search RDRAM for 8-bit, 16-bit, or 32-bit values, refine matches against the previous snapshot, and write a value or copy a GameShark code. |
| **Debug > Kernel Thread Monitor...** | Inspect guest thread snapshots and audio stalls. Optional pause controls stop emulation on an audio thread stall or a detected kernel thread fault. |
| **Settings > Settings... > ROM Maps** | Attach a GNU linker map generated for the loaded ROM to resolve debugger and kernel thread monitor symbols. |
| **Settings > Streamer Mode** (**Ctrl+Shift+F12**) | Enable **Open Capture Window** to show the game in a separate window for external capture software. |
| **Settings > Appearance** | Choose System Default, Dark, Gray, Night Mode, or a custom interface color. |

## MP4 Recording and Editing

Open **File > MP4 Recording** to choose a 480p or 720p preset. **Custom Recording** offers 30 or 60 fps and an adjustable video bitrate. The default output folder is `Recordings` beside the application.

* **Show Recording Preview** displays the current framing. Use **Fit Full Frame** to keep the full gameplay view, or **Pause Recording** and **Resume Recording** to leave sections out as you record.
* **F10** stops and saves the recording. **F11** saves the current clip and continues into a numbered MP4. **Pause Recording with F4** controls whether fast-forward pauses capture.
* An active recording continues in the same MP4 across ROM restarts, including restarts initiated by the Kernel Time Corruptor. Capture skips the reload gap.
* **YouTube Shorts** provides cropped, widescreen, and small-screen layouts at 720 × 1280 or 480 × 854, both at 30 fps. Each short stops and saves within three minutes of recorded time.
* **Edit Recording** opens a saved MP4. Mark the start and end of each unwanted section, select **Add Cut**, then select **Export Edited Copy** to save a separate MP4.
* **Open Recordings Folder** opens the default output folder. **Clear All MP4 Files** permanently deletes MP4 files in that folder after confirmation.

Recording and editing use Windows Media Foundation. Keep the recorder and editor DLLs with the rest of the portable release.

## 3D Scene Export

Open **Tools > 3D Exporter...**, choose OBJ, GLB, or VRML, a destination folder, a filename, and a positive scale. Select **Capture Next Frame** and resume emulation if paused. Textures are included by default. Each export gets a unique folder under `Exports` beside the application by default.

GLN64j, Direct3D 11, and Kernel64GL are supported. The exporter captures 3D triangles submitted during one rendered frame, including off-screen triangles, in camera-relative coordinates. Unsubmitted geometry, animations, and skeletons are outside the capture. Material effects are approximated. See the [exporter guide](docs/3D-exporter.md).

## Emulation Controls

Use **Emulation > Pause Emulation** or **F2** to pause and resume. **End Emulation** (**Ctrl+E**) closes the current game and saves its battery data while keeping the application open. Reopen a game from the **File** menu when ready.

Use **Step One Video Interrupt** (**F3**) while paused to advance one video interrupt. Hold a mapped controller input before stepping to deliver it during the step. **F4** toggles fast mode. Set its target under **Settings > Settings... > General**.

**Settings > CPU Core Style** selects **Interpreter** or **Cached Interpreter** for the next ROM open or restart (**Ctrl+R**). **Pause When Window Is Inactive** applies immediately. Owned settings and debugger dialogs count as part of the active application. Manual pauses and debugger faults stay paused when focus returns.

Press **F5** to save to the selected slot, **F7** to load it, and **F12** to capture a screenshot. **File > State Slot** shows saved previews and per-ROM cleanup options. Enable **Settings > Enable Rewind (hold Backspace)** to rewind during gameplay. See [controller settings](docs/Controller-settings.md) for input mapping.

## Kernel64GL Graphics

Select **Kernel64GL (Java OpenGL)** under **Settings > Settings... > Plugins**, apply the change, then configure the active graphics plugin. The independent Java decoder and GLSL renderer store resolution, filtering, fog, wireframe, window, and VSync settings in `Kernel64GL.config`. Saved settings apply on the next rendered frame. Resume emulation if paused. See the [Kernel64GL plugin guide](docs/Kernel64GL.md).

The **Gameplay** tab includes brightness presets, texture filtering, and **Hall of Mirrors** for undrawn areas. The **Advanced / Corruption / Debug** tab includes experimental color buffer feedback and renderer diagnostics.

## Run the Portable Release

Extract the entire Windows x64 ZIP into a writable folder and run `KernelN64.exe`. Its Java runtime and native libraries stay together in the extracted folder. Use **File > Open ROM** to open your own game image.

External tools can launch a ROM with:

```powershell
.\KernelN64.exe "C:\Games\Example.z64"
.\KernelN64.exe --rom "C:\Games\Example.z64" --state "C:\States\scene.j64state"
```

## Open in Eclipse

Install a **64-bit JDK 21 or newer**. Import this folder as an existing Eclipse project named **KernelN64**, refresh it, and run `kerneln64.Main` or the shared **KernelN64** launch configuration. Use the project folder as the working directory for saves and settings. GLN64j and D3D11 find their bundled native DLLs automatically; no manual library-path setup is required.

## Build the Windows Package

Requirements: Windows x64, a JDK 21+, Visual Studio or Build Tools with **Desktop development with C++**, the Windows 10/11 SDK, and the Windows .NET Framework C# compiler.

```powershell
$env:JAVA_HOME = "C:\Path\To\Your\JDK"
.\launcher\Build.ps1
```

Alternatively, pass `-Jdk "C:\Path\To\Your\JDK"`. The build discovers Visual C++ with `vswhere` and writes the portable application to `dist/KernelN64`. It also refreshes Eclipse's compiled classes. The included JOGL/GlueGen dependencies are retained in `KernelN64winportable` for compatibility with existing project configuration.

The source snapshot includes the main application and the native renderer and recording sources. It omits testing fixtures and automated testing files.

## Documentation and Limitations

* [Source layout](docs/Source-layout.md)
* [SM64 decomp cheat mapping](docs/SM64-decomp-cheats.md)
* [Standalone GameShark firmware support](docs/GameShark-firmware.md)
* [Inspector and savestates](docs/Inspector-and-savestates.md)

Direct3D 11 is experimental; some N64 rasterization behavior is approximated. Standalone GameShark support provides firmware menu emulation, not a physical pass-through cartridge. Audio distortion presets are experiments and can destabilize a game; documented approximations are labeled in the preset notes.

## Notices

Read [third-party notices](THIRD-PARTY-NOTICES.md) and [release preparation](docs/Release-preparation.md) before publishing this snapshot. GPL text is retained in `COPYING`, and original copyright/license notices remain in source files. Some inherited files also retain Project64 noncommercial-use terms; this snapshot does not replace or resolve those terms with a blanket license.

## 3.0 Inspection Tools

The **Debug** menu includes a display list inspector and host elapsed-time profiler. Capture one frame to inspect executed commands, decoder identity, graphics fields, and a grayscale TMEM byte preview. Unsupported fields remain raw. Capture is bounded to 100,000 commands and 32 MiB. The profiler reports host time spent on the core, graphics and audio lists, other RSP work, presentation, and pacing.

Disk savestates receive optional PNG previews with content-hash sidecars. Missing previews never block state loading. Keep sidecars beside their state files.

## Scene Compatibility Matrix

Open **Tools > Compatibility Database...**, select a ROM revision, then open **Scene Matrix...**. Add a result for each scene and graphics plugin you try. Rate boot or scene entry, graphics, audio, and save and load behavior separately. Each local compatibility note records the date of the observation. Scenes without observations stay unrated.
