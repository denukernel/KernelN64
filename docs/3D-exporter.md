# 3d scene exporter

open a game with GLN64j, Direct3D 11 or Kernel64GL, then open
**Tools > 3D Exporter...**. choose a format, destination folder, filename and
positive scale. **Include textures** is enabled by default. select
**Capture next frame** and resume the game if it is paused. the window is
modeless, so the normal pause and resume controls remain available.

capture starts at the next video boundary and finishes after the first interval
containing exportable geometry. empty video intervals are skipped for up to
120 interrupts. all display lists within that interval belong to the same
capture. writing runs in the background. **Cancel** or closing the exporter
cancels pending work and removes partial output. stopping or restarting the
game, restoring a savestate, or changing plugins also cancels pending work.

each export creates a unique folder containing the selected file and
`export-notes.txt`. **Open output folder** opens the latest successful result.
the default destination is `Exports` under the application working folder.

## formats

| format | output | appearance |
| --- | --- | --- |
| OBJ | `.obj`, `.mtl` and PNG images | UVs, material textures, approximate opacity and the common vertex RGB extension; color support depends on the importer |
| GLB | one `.glb` file | embedded PNG images, vertex RGBA, texture wrapping, sidedness and approximate alpha modes; unlit glTF 2.0 materials |
| VRML | VRML97 `.wrl` and PNG images | indexed triangle meshes, vertex RGB, texture wrapping and approximate material transparency |

keep OBJ and VRML files beside their material and texture files. GLB embeds its
images. scale defaults to `1`; all formats use the same right-handed,
camera-relative positions with positive y pointing up. export positions retain
3d depth instead of baking the perspective divide into a flat mesh.

## limits

- captures only geometry submitted by the game. display-list culling can prevent
  entire objects or rooms from being submitted. this is not a full-level ripper.
- captures triangles before renderer frustum rejection and near-plane clipping.
  rectangle and line commands are excluded, but triangle-based HUD elements
  may remain. grouping follows materials, not game object identities.
- does not export animation, bones, collision, scripts or original asset names.
- lighting colors are captured from the decoder. N64 combiners, fog, coverage,
  framebuffer effects and multi-texture materials are approximated; only the
  first used texture is exported for a multi-texture material.
- screen-coordinate vertex edits and singular projection transforms cannot be
  reliably reconstructed. affected triangles are skipped with a warning.
- capture is bounded to 250,000 triangles and 16,777,216 texture pixels. a limit,
  invalid coordinates or a write error fails the export rather than silently
  truncating it. one image is limited to 4,194,304 pixels.

exported game content is local output. `Exports` is ignored by version control
and is not included in portable releases. capture metadata is not stored in
savestates.
