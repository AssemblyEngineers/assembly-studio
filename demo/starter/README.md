# Meadow pavilion

Enter from the south stair. The sandstone floor has two granite inlays, four dark oak pillars, and a stepped prismarine roof. The design fits on one synthetic meadow at chunk `(0, 0)`. Low banks along the west and north edges mark the shape of the ground. The floor starts above the meadow, with its platform and stair supported at `y = 0`.

## Replay

Open sample on Welcome opens `sites/pavilion`. The site has two files, `site.ae` and `pavilion.ae`. The design starts with `cells platform`. The language recording contains the bound elements, source spans, and cell runs. The Inspector exchanges use each element's relative path and zero-based start. The tool and job lists are empty responses from the Engine.

The Inspector's **Browse blocks** command searches the read-only block list by name or ID. The recording contains one file under `block-lists/pavilion/` with the same bytes and SHA-256 filename as the reduced registry passed to the Engine. It includes the six design materials and the meadow's air, grass blocks, dirt, and stone, including the grass block's `snowy` property. Studio copies the list with the rest of the sample and reads it outside the site's Engine input store.

`serve/scene.jsonl` contains two detail 0 `ae/scene/tiles` exchanges. Both use the stored meadow snapshot and null assets and registry. The world request has no compile. The design request uses the retained snapshot token from `ae/elements` after opening both design files in the same serve session. Resolve each reply's tile path under `serve/scene`. Each tile covers a 64-by-64 column. The meadow is the only chunk with world data.

The generator finds the cell just inside each face using the Engine's winding. World tints come from the meadow blocks and the direction of the grass face. Design tints come from the recorded element cell runs. The generator checks that the design tile has exactly one outward quad for every exposed design face. It replaces fallback magenta with RGB and clears the design's live write marks so Studio draws the finished materials. It preserves the Engine's geometry, shade flags, opacity, counts, and replies. Top and Side use the world tile for terrain and the recorded cells for the design.

## Verify or regenerate

From the repository root, use the installed `ae` from the revision named in `tools/engine-runtime/runtime-revision`.

```sh
python3 tools/record-starter.py "$AE_RUNTIME/ae"
```

Add `--write` to refresh changed recordings. The script copies the two design files into a disposable directory under `build/`, generates a one-chunk snapshot in the same format as the Earthworks fixture, and writes a reduced block registry for its vanilla materials. It runs `ae --json fmt --check`, `ae serve --snapshot … --registry …`, and `ae --json plan --snapshot … --registry …`. It verifies the checked-in recordings byte for byte by default. If the registry digest changes, update its filename in [the example file inventory](../../app/src/main/resources/org/assemblyengine/studio/example-files.txt) so the new file ships in the distribution. The workspace uses only kernel `cells` and needs no component, artwork, or server.

The pinned Engine passed the component, source, reference, registry, and world checks with zero findings. The plan `p-fd3c2fa1c87bd863` contains 448 changed cells from 16 elements. The world tile contains 814 opaque quads and the design tile contains 674. Only the plan's finding summary is replayed. Engine `check` is for an applied receipt, so the source and world checks here come from `ae serve`.
