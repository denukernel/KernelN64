# texture inspection and savestate cleanup

open debug > display list inspector, capture a frame, then select a command and a texture tile (0 through 7). previews use immutable copies of tmem, tile dimensions, format, stride, palette, and tlut mode at that command. rgba16/32, ci4/8, ia4/8/16, i4/8, and yuv16 are decoded. transparent pixels appear over a checkerboard. unavailable or unsupported tiles display a reason instead of a fabricated image. previews show the tile contents before the selected command executes; they do not apply texture filtering, combiner effects, or geometry mapping. yuv uses standard yuv conversion.

file > state slot provides delete selected savestate and clear savestates for current rom. settings > wipe all savestates removes states in the emulator save folder for every rom. each action shows a warning and requires confirmation. preview sidecars are removed with the state. rom matching uses the saved rom hash, including legacy state folders. externally exported states outside the emulator save folder are retained.

battery saves, controller pak data, rom images, settings, and the protected main test savestate are retained. symbolic links are not followed. files changed after confirmation are rejected. deletion does not reset the running game; in-memory rewind history is cleared after successful deletion.
