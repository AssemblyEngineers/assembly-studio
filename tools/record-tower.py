"""Verify or regenerate the demo's tall world structure with an already installed Engine.

The demo's recorded terrain (`demo/serve/scene.jsonl`) is a capture of a real server whose
snapshot is not kept, and it holds nothing above y 63. This script builds one more world tile
from a synthetic snapshot: a 37 block tower with a corridor one block wide and floors that are
open above, an annex, and a hill with a cave mouth. The Engine's own `ae/scene/tiles` makes the
tile, so the quads, shades and textures are the Engine's. Nothing in the tile is edited here.
"""

import argparse
from hashlib import sha256
from itertools import groupby
import json
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from importlib.util import module_from_spec, spec_from_file_location

ROOT = Path(__file__).resolve().parents[1]
SERVE = ROOT / "demo/serve"
OUTPUT = ("tower.jsonl", "scene/.ae/scene/tiles/{key}.json")
ASSETS = Path.home() / "Library/Caches/AssemblyStudio/real-terrain-v1/assets.zip"
SOURCE = "Pinned Engine, synthetic tower snapshot"

# Tile (2, -2) of the demo world: chunks 8 to 11 east, -8 to -5 south, so x 128 to 191 and z -128
# to -65. The demo site's bounds are x 64 to 191, y 40 to 120 and z -96 to 31, which hold
# everything built here (the hill stops at z -96).
CHUNK_X, CHUNK_Z, CHUNKS = 8, -8, 4
MIN_Y, HEIGHT = 48, 64
SURFACE = 63
REGION = {"min": [128, 0, -128], "max": [191, 0, -65]}

# The tower is 17 blocks square, with its first floor on the meadow and a roof at y 99.
TOWER_X, TOWER_Z = (140, 156), (-92, -76)
FLOORS = (63, 69, 75, 81, 87, 93)
ROOF = 99
SHAFT_X, SHAFT_Z = (152, 154), (-90, -88)
# The annex is a hall on the tower's east side, joined through the wall at z -86 to -84.
ANNEX_X, ANNEX_Z = (156, 164), (-90, -80)
# The hill rises on the east. A tunnel three blocks wide enters its west face with a floor one
# block below the meadow, and opens into a chamber.
HILL_X, HILL_Z, HILL_TOP = (168, 190), (-96, -82), 13
TUNNEL_X, TUNNEL_Z, TUNNEL_Y = (168, 181), (-92, -90), (63, 65)
CHAMBER_X, CHAMBER_Z, CHAMBER_Y = (178, 186), (-95, -87), (63, 68)


def between(value, bounds):
    return bounds[0] <= value <= bounds[1]


def ground(x, y, z):
    rise = 0
    if between(x, HILL_X) and between(z, HILL_Z):
        edge = min(z - HILL_Z[0], HILL_Z[1] - z)
        rise = max(0, min(x - HILL_X[0] + 1, HILL_TOP, 2 * edge))
    surface = SURFACE + rise
    carved = ((between(x, TUNNEL_X) and between(z, TUNNEL_Z) and between(y, TUNNEL_Y))
              or (between(x, CHAMBER_X) and between(z, CHAMBER_Z) and between(y, CHAMBER_Y)))
    if y > surface or carved:
        return "air"
    if y == surface:
        return "grass_block"
    return "dirt" if y >= surface - 3 else "stone"


def tower(x, y, z):
    """The block of the tower at a cell inside its footprint, or None above and below it."""
    if y < FLOORS[0] or y > ROOF + 1:
        return None
    ring = x in TOWER_X or z in TOWER_Z
    corner = x in TOWER_X and z in TOWER_Z
    if y == ROOF:
        return "deepslate_bricks"
    if y == ROOF + 1:
        return ("cobblestone" if corner else "stone_bricks") if ring else "air"
    shaft = between(x, SHAFT_X) and between(z, SHAFT_Z)
    if y in FLOORS:
        return "air" if shaft and y != FLOORS[0] else "oak_planks"
    if not ring:
        return corridor(x, y, z)
    floor = max(level for level in FLOORS if level <= y)
    door = z == TOWER_Z[1] and between(x, (147, 149)) and y <= FLOORS[0] + 3
    hatch = x == TOWER_X[1] and between(z, (-86, -84)) and y <= FLOORS[0] + 3
    # One window on each wall face at each floor, a block wide and two high.
    window = floor + 2 <= y <= floor + 3 and (
        (z in TOWER_Z and x in (143, 148, 153)) or (x in TOWER_X and z in (-88, -84, -80)))
    if door or hatch or window:
        return "air"
    return "cobblestone" if corner else "stone_bricks"


def corridor(x, y, z):
    # Two walls leave a passage at x 148, one block wide, from the door north to the hall.
    if y < FLOORS[1] and x in (147, 149) and -86 <= z <= -77:
        return "cobblestone"
    return "air"


def annex(x, y, z):
    if y < FLOORS[0] or y > FLOORS[0] + 6:
        return None
    ring = x in ANNEX_X or z in ANNEX_Z
    if y == FLOORS[0]:
        return "oak_planks"
    if y == FLOORS[0] + 6:
        return "spruce_planks"
    return "spruce_planks" if ring else "air"


def block(x, y, z):
    if between(x, TOWER_X) and between(z, TOWER_Z) and (found := tower(x, y, z)):
        return found
    if between(x, ANNEX_X) and between(z, ANNEX_Z) and (found := annex(x, y, z)):
        return found
    return ground(x, y, z)


def properties(name):
    return {"snowy": "false"} if name == "grass_block" else {}


def snapshot_chunk(cx, cz):
    palette, runs = [], []
    cells = (block(cx * 16 + dx, y, cz * 16 + dz)
             for y in range(MIN_Y, MIN_Y + HEIGHT) for dz in range(16) for dx in range(16))
    for name, group in groupby(cells):
        if name not in palette:
            palette.append(name)
        runs.extend((palette.index(name), sum(1 for _ in group)))
    return {"chunk": [cx, cz], "status": "ok", "runs": runs,
            "palette": [{"block": f"minecraft:{name}", "properties": properties(name)}
                        for name in palette]}


def snapshot():
    return {
        "box": {"count_x": CHUNKS, "count_z": CHUNKS, "cx": CHUNK_X, "cz": CHUNK_Z},
        "chunks": [snapshot_chunk(CHUNK_X + i, CHUNK_Z + j)
                   for j in range(CHUNKS) for i in range(CHUNKS)],
        "dimension": "minecraft:overworld", "height": HEIGHT, "min_y": MIN_Y, "tick": 800,
    }


def starter():
    # Importing the starter script must not leave bytecode in the checkout.
    sys.dont_write_bytecode = True
    spec = spec_from_file_location("record_starter", ROOT / "tools/record-starter.py")
    module = module_from_spec(spec)
    sys.modules["record_starter"] = module
    spec.loader.exec_module(module)
    return module


def record(engine, site, assets):
    helpers = starter()
    names = sorted({name for name in
                    {block(x, y, z) for x in range(128, 192) for z in range(-128, -64)
                     for y in range(MIN_Y, MIN_Y + HEIGHT)}})
    shutil.copyfile(assets, site / "assets.zip")
    (site / "site.ae").write_text(
        'site tower {\n  language = 1\n  dimension = "minecraft:overworld"\n'
        "  bounds = { min = [128, 48, -128] max = [191, 111, -65] }\n}\n", "utf-8")
    digest = helpers.store(site, "snapshots", snapshot())
    registry = helpers.registry_input(site, names)
    context = ("--snapshot", digest, "--registry", registry)
    with subprocess.Popen([engine, "serve", *context], cwd=site, stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE) as child:
        serve = helpers.Serve(child)
        try:
            serve.call("initialize", {"rootUri": site.as_uri(), "capabilities": {}})
            serve.send("initialized", {})
            params = {"assets": "assets.zip", "compile": None, "detail": 0, "layers": ["world"],
                      "region": REGION, "registry": None, "snapshot": digest[:12]}
            exchange = serve.exchange("ae/scene/tiles", params)
            exchange["source"] = SOURCE
            serve.call("shutdown")
            serve.send("exit")
            child.wait(timeout=helpers.TIMEOUT)
        finally:
            if child.poll() is None:
                child.kill()
    ref, = exchange["result"]["tiles"]
    tile = (site / ref["path"]).read_bytes()
    key = ref["key"].removeprefix("sha256:")
    print(f"ae serve {' '.join(context)}")
    print(f"ae/scene/tiles: {ref['quads']} quads in tile {ref['tx']},{ref['tz']}, key {key}")
    return {OUTPUT[0]: helpers.json_bytes(exchange) + b"\n",
            OUTPUT[1].format(key=key): helpers.json_bytes(json.loads(tile)) + b"\n"}


def owned_tiles():
    """Tile files this script wrote: the ones the checked-in tower.jsonl lists, or a tile at the
    tower's coordinates that no recording lists any more."""
    folder = SERVE / "scene/.ae/scene/tiles"
    owned = set()
    recording = SERVE / OUTPUT[0]
    if recording.exists():
        for line in recording.read_text("utf-8").splitlines():
            for ref in json.loads(line)["result"]["tiles"]:
                owned.add(ref["path"].removeprefix(".ae/scene/tiles/"))
    for path in folder.glob("*.json"):
        tile = json.loads(path.read_bytes())
        if (tile["tx"], tile["tz"], tile["detail"], tile["layer"]) == (2, -2, 0, "world"):
            owned.add(path.name)
    return {f"scene/.ae/scene/tiles/{name}" for name in owned if (folder / name).exists()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ae", type=Path, help="path to the pinned Engine's ae executable")
    parser.add_argument("--assets", type=Path, default=ASSETS,
                        help="the asset archive the demo's other tiles were built with")
    parser.add_argument("--write", action="store_true", help="update the checked-in recordings")
    args = parser.parse_args()
    build = ROOT / "build"
    build.mkdir(exist_ok=True)
    with TemporaryDirectory(prefix="tower-", dir=build) as copy:
        output = record(args.ae.resolve(strict=True), Path(copy), args.assets.resolve(strict=True))
    changed = {path for path, data in output.items()
               if not (SERVE / path).exists() or (SERVE / path).read_bytes() != data}
    stale = owned_tiles() - output.keys()
    if args.write:
        for relative in sorted(changed):
            path = SERVE / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(output[relative])
        for relative in sorted(stale):
            (SERVE / relative).unlink(missing_ok=True)
    elif changed or stale:
        raise SystemExit("Recordings differ: " + ", ".join(sorted(changed))
                         + (" Superseded: " + ", ".join(sorted(stale)) if stale else ""))
    else:
        print(f"Verified {len(output)} recordings byte for byte")


if __name__ == "__main__":
    main()
