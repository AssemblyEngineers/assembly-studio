# Meadow pavilion

Enter from the south stair. The sandstone floor has two granite inlays, four dark oak pillars, and a stepped prismarine roof. The design fits on one synthetic meadow at chunk `(0, 0)`. Low banks along the west and north edges mark the shape of the ground. The floor starts above the meadow, with its platform and stair supported at `y = 0`.

## Replay

Open `sites/pavilion` with `DemoSite.open`. The site has two files, `site.ae` and `pavilion.ae`. The design starts with `cells platform`. The language recording contains the bound elements, source spans, and cell runs. The Inspector exchanges use each element's relative path and zero-based start. The tool and job lists are empty responses from the Engine.

`serve/scene.jsonl` contains one `ae/scene/tiles` exchange for the world layer. Ask for detail `0`, snapshot `8c4b99b178d9`, and the region from `[0, 0, 0]` through `[15, 0, 15]`, with null assets, compile, and registry. Resolve the reply's tile path under `serve/scene`. The tile covers a 64-by-64 column according to the scene protocol. Only the origin chunk has world data. For each Engine quad, the recording replaces the fallback magenta with a plain RGB tint for grass, dirt, or stone. Geometry, shading flags, counts, and the reply come from the Engine.

## Verify or regenerate

From the repository root, use the installed `ae` from the revision named in `tools/engine-runtime/runtime-revision`.

```sh
python3 tools/record-starter.py "$AE_RUNTIME/ae"
```

Add `--write` to refresh the recordings. The script copies the two design files into a disposable directory under `build/`, generates a one-chunk snapshot in the same format as the Earthworks fixture, and writes a reduced block registry for its vanilla materials. It runs `ae --json fmt --check`, `ae serve --snapshot … --registry …`, and `ae --json plan --snapshot … --registry …`. It verifies the checked-in recordings byte for byte by default. The workspace uses only kernel `cells` and needs no component, artwork, or server.

The pinned Engine passed the component, source, reference, registry, and world checks with zero findings. The plan `p-fd3c2fa1c87bd863` contains 448 changed cells from 16 elements. The world tile contains 814 opaque quads. Only the plan's finding summary is replayed. Engine `check` is for an applied receipt, so the source and world checks here come from `ae serve`.
