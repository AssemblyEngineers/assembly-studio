"""Verify or regenerate the pavilion recordings with an already installed Engine."""

import argparse
from dataclasses import dataclass
from hashlib import sha256
from itertools import groupby
import json
from pathlib import Path
from queue import Empty, Queue
import re
import shutil
import subprocess
from tempfile import TemporaryDirectory
from threading import Thread


ROOT = Path(__file__).resolve().parents[1]
STARTER = ROOT / "demo/starter"
DESIGNS = ("pavilion.ae", "site.ae")
MIN_Y, HEIGHT, SIDE = -4, 32, 16
TIMEOUT = 20
SOURCE = "Pinned Engine, synthetic pavilion site"
DESIGN_TINTS = {
    "minecraft:polished_andesite": 0x999C9D,
    "minecraft:smooth_sandstone": 0xDBC79C,
    "minecraft:polished_granite": 0xAB725B,
    "minecraft:dark_oak_planks": 0x614933,
    "minecraft:dark_prismarine": 0x395A57,
    "minecraft:prismarine_bricks": 0x608B7B,
}


@dataclass
class DesignCapture:
    compile: str
    versions: dict[str, int]
    blocks: dict[tuple[int, int, int], str]
    element_count: int


def json_bytes(value):
    return json.dumps(value, sort_keys=True, separators=(",", ":")).encode("utf-8")


def store(site, kind, value):
    data = json_bytes(value)
    digest = sha256(data).hexdigest()
    folder = site / ".ae" / kind
    folder.mkdir(parents=True)
    (folder / f"{digest}.json").write_bytes(data)
    return digest


def terrain(x, y, z):
    # The banks stay outside the design footprint and leave the south stair on level ground.
    bank = (x < 2 and z < 9) or (z < 2 and 3 <= x < 13)
    surface = 0 if bank else -1
    if y > surface:
        return "air"
    if y == surface:
        return "grass_block"
    return "dirt" if y >= surface - 2 else "stone"


def properties(block):
    return {"snowy": "false"} if block == "grass_block" else {}


def snapshot_input(site):
    # As in the Earthworks fixture, runs traverse X, then Z, then Y. Palette entries first
    # appear in order in the runs. The shallow synthetic extent keeps the tile small.
    palette = []
    runs = []
    blocks = (terrain(x, y, z) for y in range(MIN_Y, MIN_Y + HEIGHT)
              for z in range(SIDE) for x in range(SIDE))
    for block, cells in groupby(blocks):
        if block not in palette:
            palette.append(block)
        runs.extend((palette.index(block), sum(1 for _ in cells)))
    snapshot = {
        "box": {"count_x": 1, "count_z": 1, "cx": 0, "cz": 0},
        "chunks": [{"chunk": [0, 0], "status": "ok", "runs": runs,
                    "palette": [{"block": f"minecraft:{block}", "properties": properties(block)}
                                for block in palette]}],
        "dimension": "minecraft:overworld", "height": HEIGHT, "min_y": MIN_Y, "tick": 800,
    }
    names = set(palette)
    names.update(re.findall(r'"minecraft:([a-z_]+)"', (site / DESIGNS[0]).read_text("utf-8")))
    return store(site, "snapshots", snapshot), sorted(names)


def registry_input(site, names):
    # These vanilla states are air or full, sturdy cubes. The Engine needs no component pack
    # to check them against this reduced registry dump.
    faces = ["down", "up", "north", "south", "west", "east"]
    blocks = {}
    for name in names:
        traits = {"block_entity": False}
        if name != "air":
            traits["sturdy"] = [{"faces": faces, "when": {}}]
        blocks[f"minecraft:{name}"] = {
            "mod": "minecraft", "traits": traits,
            "states": {"default": properties(name), "properties":
                       {"snowy": ["false", "true"]} if name == "grass_block" else {}},
        }
    return store(site, "registry", {"blocks": blocks, "game": "1.20.1",
                                   "mods": {"minecraft": "1.20.1"}})


def cli(engine, site, *args):
    run = subprocess.run([engine, "--json", *args], cwd=site, capture_output=True, timeout=TIMEOUT)
    if run.returncode:
        raise RuntimeError(run.stdout.decode() + run.stderr.decode())
    return [json.loads(line) for line in run.stdout.splitlines()][-1]


class Serve:
    def __init__(self, child):
        self.child = child
        self.replies = Queue()
        self.notices = []
        self.sequence = 0
        Thread(target=self.read, daemon=True).start()

    def read(self):
        try:
            stream = self.child.stdout
            while line := stream.readline():
                headers = {}
                while line.strip():
                    name, value = line.split(b":", 1)
                    headers[name.lower()] = value.strip()
                    line = stream.readline()
                self.replies.put(json.loads(stream.read(int(headers[b"content-length"]))))
            self.replies.put(EOFError("ae serve closed its output"))
        except Exception as failure:
            self.replies.put(failure)

    def send(self, method, params=None, **envelope):
        frame = {"jsonrpc": "2.0", "method": method, **envelope}
        if params is not None:
            frame["params"] = params
        data = json_bytes(frame)
        self.child.stdin.write(f"Content-Length: {len(data)}\r\n\r\n".encode() + data)
        self.child.stdin.flush()

    def call(self, method, params=None):
        self.sequence += 1
        self.send(method, params, id=self.sequence)
        while True:
            try:
                frame = self.replies.get(timeout=TIMEOUT)
            except Empty as failure:
                raise TimeoutError(f"ae serve did not answer {method}") from failure
            if isinstance(frame, Exception):
                raise frame
            if frame.get("id") == self.sequence:
                if "error" in frame:
                    raise RuntimeError(f"{method}: {frame['error']}")
                return frame["result"]
            self.notices.append(frame)

    def exchange(self, method, params=None):
        return {"method": method, "params": params or {}, "result": self.call(method, params),
                "source": SOURCE}


def language_registry(platform):
    # DemoLanguageServer's compact kind list is a projection of the real members response.
    members = [{"name": member["name"], "type": member["type"].lower(),
                "required": member["presence"] == "required", "doc": member["description"]}
               for member in platform["members"]]
    return {"components": [{"id": "kernel", "version": "", "kind": "kernel", "kinds": [
        {"name": "cells", "doc": "Fills a box of cells with one block.", "members": members},
    ]}]}


def catalog(engine, site):
    # The workbench's catalog projection includes concern where its demo classifies the finding.
    bookkeeping = ("AE1001", "AE2003", "AE3004")
    findings = {}
    for code in (*bookkeeping, "AE4090"):
        entry = cli(engine, site, "explain", code)
        findings[code] = {k: v for k, v in entry.items() if k not in {"event", "code"}}
        if code in bookkeeping:
            findings[code]["concern"] = "bookkeeping"
    return {"findings": findings}


def cube_face(vertices, unit):
    raw = [vertices[i:i + 3] for i in range(0, 20, 5)]
    if any(value % unit for corner in raw for value in corner):
        raise ValueError(f"Expected a cell-aligned quad: {raw}")
    corners = [tuple(value // unit for value in corner) for corner in raw]
    bounds = list(zip(*corners))
    cell = [min(values) for values in bounds]
    size = [max(values) - low for values, low in zip(bounds, cell)]
    if sorted(size) != [0, 1, 1] or len(set(corners)) != 4:
        raise ValueError(f"Expected a unit cube face: {corners}")
    axis = size.index(0)
    a, b = (axis + 1) % 3, (axis + 2) % 3
    p, q, r = corners[:3]
    normal = (q[a] - p[a]) * (r[b] - p[b]) - (q[b] - p[b]) * (r[a] - p[a])
    # Winding gives the outward normal. On a positive face, the owning cell is one lower.
    if normal > 0:
        cell[axis] -= 1
    return tuple(cell), axis, normal


def meadow_tint(face):
    cell, axis, normal = face
    block = terrain(*cell)
    if block == "grass_block" and axis == 1 and normal > 0:
        return 0x829E62 if cell[1] == 0 else 0x719450
    return {"grass_block": 0x788456, "dirt": 0x927659, "stone": 0x72746C}[block]


def design_tints(faces, blocks):
    # Every outward face between a design cell and an empty design cell must occur exactly once.
    remaining = set()
    for cell in blocks:
        for axis in range(3):
            for normal in (-1, 1):
                adjacent = list(cell)
                adjacent[axis] += normal
                if tuple(adjacent) not in blocks:
                    remaining.add((cell, axis, normal))
    tints = []
    for face in faces:
        if face not in remaining:
            raise ValueError(f"Unexpected or duplicate design face: {face}")
        remaining.remove(face)
        tints.append(DESIGN_TINTS[blocks[face[0]]])
    if remaining:
        raise ValueError(f"Missing {len(remaining)} exposed design faces")
    return tints


def capture_tile(site, ref, layer):
    tile = json.loads((site / ref["path"]).read_bytes())
    quads = tile["quads"]
    if (tile["layer"] != layer or ref["layer"] != layer
            or (tile["tx"], tile["tz"], tile["detail"]) != (0, 0, 0)):
        raise ValueError(f"Expected one {layer} tile at the origin")
    if (tile["assets"] is not None or tile["textures"]
            or set(quads["textures"]) != {-1} or set(quads["translucent"]) != {0}
            or set(quads["shades"]) != {1} or set(quads["tints"]) != {0xFF00FF}):
        raise ValueError(f"Expected opaque, shaded {layer} fallback cubes without textures")
    if layer == "design" and (tile["unknown"] or set(quads["marks"]) != {1}):
        raise ValueError("Expected the pavilion design to contain only written cells")
    vertices = quads["vertices"]
    if len(vertices) != 20 * ref["quads"] or tile["count"] != ref["quads"]:
        raise ValueError(f"Mismatched quad count for the {layer} tile")
    faces = [cube_face(vertices[i:i + 20], tile["unit"]) for i in range(0, len(vertices), 20)]
    return tile, faces


def scene_recordings(serve, site, snapshot, design):
    out = {}
    exchanges = []
    counts = {}
    for layer, compile_token, top in (("world", None, 0),
                                      ("design", design.compile, max(y for _, y, _ in design.blocks))):
        params = {"assets": None, "compile": compile_token, "detail": 0, "layers": [layer],
                  "region": {"min": [0, 0, 0], "max": [SIDE - 1, top, SIDE - 1]},
                  "registry": None, "snapshot": snapshot[:12]}
        exchange = serve.exchange("ae/scene/tiles", params)
        result = exchange["result"]
        versions = design.versions if layer == "design" else {}
        if result["stale"] or result["compile"] != compile_token or result["versions"] != versions:
            raise ValueError(f"Mismatched compile for the {layer} tile")
        ref, = result["tiles"]
        tile, faces = capture_tile(site, ref, layer)
        if layer == "design":
            tile["quads"]["tints"] = design_tints(faces, design.blocks)
            # The live write mark mixes in a review color. The sample shows the finished material.
            tile["quads"]["marks"] = [0] * len(faces)
        else:
            tile["quads"]["tints"] = [meadow_tint(face) for face in faces]
        out[f"serve/scene/{ref['path']}"] = json_bytes(tile) + b"\n"
        exchanges.append(exchange)
        counts[layer] = ref["quads"]
    out["serve/scene.jsonl"] = b"".join(json_bytes(line) + b"\n" for line in exchanges)
    return out, counts


def add_blocks(blocks, cells):
    for run in cells["runs"]:
        block = run["block"]
        if run["role"] != "write" or run["length"] <= 0 or block not in DESIGN_TINTS:
            raise ValueError(f"Expected a run of a pavilion material: {run}")
        for x in range(run["x"], run["x"] + run["length"]):
            point = (x, run["y"], run["z"])
            if point in blocks:
                raise ValueError(f"Overlapping pavilion cells at {point}")
            blocks[point] = block


def editor_recordings(serve, site, plan):
    serve.call("initialize", {"rootUri": site.as_uri(),
                              "capabilities": {"experimental": {"ae": {"status": True}}}})
    serve.send("initialized", {})
    for name in DESIGNS:
        path = site / name
        serve.send("textDocument/didOpen", {"textDocument": {
            "uri": path.as_uri(), "version": 1, "languageId": "ae", "text": path.read_text("utf-8"),
        }})
    elements = serve.call("ae/elements")
    versions = {name: 1 for name in DESIGNS}
    if elements["stale"] or elements["versions"] != versions:
        raise ValueError("The element result did not use both open designs")
    if not elements["elements"] or elements["elements"][0]["name"] != "platform":
        raise ValueError("The first authored element must be platform")

    lsp = {"elements.json": elements}
    inspector = []
    design = DesignCapture(elements["snapshot"], versions, {}, len(elements["elements"]))
    for element in elements["elements"]:
        target = {"path": element["path"], "start": element["range"]["start"]}
        exchange = serve.exchange("ae/workspace/members", target)
        inspector.append(exchange)
        cells = serve.call("ae/elementCells", {**target, "snapshot": elements["snapshot"]})
        lsp[f"cells/{element['name']}.json"] = cells
        for reply in (exchange["result"], cells):
            if reply["stale"] or reply["snapshot"] != elements["snapshot"] or reply["versions"] != versions:
                raise ValueError(f"Mismatched element snapshot for {element['name']}")
        add_blocks(design.blocks, cells)

    status = next(f["params"] for f in reversed(serve.notices) if f["method"] == "ae/status"
                  and f["params"]["versions"] == versions)
    if any(status["counts"].values()) or any(c["state"] != "passed" for c in status["checks"]):
        raise ValueError(f"The Engine did not pass all design checks: {status}")
    files = {name: {"uri": name, "version": versions[name], "diagnostics": []} for name in DESIGNS}
    for frame in serve.notices:
        if frame["method"] == "textDocument/publishDiagnostics":
            params = frame["params"]
            for name in DESIGNS:
                if params["uri"] == (site / name).as_uri() and params["version"] == versions[name]:
                    files[name]["diagnostics"] = params["diagnostics"]
    lsp["states/ready.json"] = {"files": list(files.values()),
                                "plan": {"id": plan["plan_id"], "stale": False,
                                         "findings": plan["findings"]}}
    lsp["registry.json"] = language_registry(inspector[0]["result"])
    out = {f"lsp/pavilion/{path}": json_bytes(value) + b"\n" for path, value in lsp.items()}
    out["serve/inspector.jsonl"] = b"".join(json_bytes(line) + b"\n" for line in inspector)
    return out, design, status["checks"]


def record(engine, site):
    for name in DESIGNS:
        shutil.copyfile(STARTER / "sites/pavilion" / name, site / name)
    snapshot, blocks = snapshot_input(site)
    registry = registry_input(site, blocks)
    context = ("--snapshot", snapshot, "--registry", registry)
    cli(engine, site, "fmt", "--check")
    plan = cli(engine, site, "plan", *context)
    plan_dir = site / plan["path"]
    manifest = json.loads((plan_dir / "manifest.json").read_bytes())
    changes = sum(len(json.loads(p.read_bytes())) for p in plan_dir.glob("cells/*.json"))
    if manifest["blocking"] or not changes or plan["findings"]:
        raise ValueError(f"Expected real changes and a clean plan: {plan}")

    with subprocess.Popen([engine, "serve", *context], cwd=site, stdin=subprocess.PIPE,
                          stdout=subprocess.PIPE) as child:
        serve = Serve(child)
        try:
            out, design, checks = editor_recordings(serve, site, plan)
            scene, quads = scene_recordings(serve, site, snapshot, design)
            out.update(scene)
            out["serve/discovery.jsonl"] = b"".join(
                json_bytes(serve.exchange(method)) + b"\n" for method in ("ae/tool/list", "ae/job/list"))
            serve.call("shutdown")
            serve.send("exit")
            child.wait(timeout=TIMEOUT)
            if child.returncode:
                raise RuntimeError(f"ae serve exited with status {child.returncode}")
        finally:
            if child.poll() is None:
                child.kill()
    out["lsp/catalog.json"] = json_bytes(catalog(engine, site)) + b"\n"
    # The browser checks the digest in the filename, so publish the exact Engine input bytes.
    registry_file = f"{registry}.json"
    out[f"block-lists/pavilion/{registry_file}"] = (site / ".ae/registry" / registry_file).read_bytes()
    print("ae --json fmt --check: two canonical design files")
    print("ae serve", *context)
    print("  Passed " + ", ".join(check["name"] for check in checks) + " with zero findings")
    print("ae --json plan", *context)
    print(f"  {plan['plan_id']}: {design.element_count} elements, {changes} changed cells, zero findings")
    print(f"ae/scene/tiles: {quads['world']} world quads, {quads['design']} design quads")
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("ae", type=Path, help="path to the pinned Engine's ae executable")
    parser.add_argument("--write", action="store_true", help="update the checked-in recordings")
    args = parser.parse_args()
    build = ROOT / "build"
    build.mkdir(exist_ok=True)
    with TemporaryDirectory(prefix="starter-", dir=build) as copy:
        output = record(args.ae.resolve(strict=True), Path(copy))
    generated = ("block-lists/pavilion/*.json", "lsp/catalog.json", "lsp/pavilion/*.json",
                 "lsp/pavilion/states/*.json",
                 "lsp/pavilion/cells/*.json", "serve/*.jsonl", "serve/scene/.ae/scene/tiles/*.json")
    committed = {p.relative_to(STARTER).as_posix() for glob in generated for p in STARTER.glob(glob)}
    obsolete = committed - output.keys()
    changed = {path for path, data in output.items()
               if path not in committed or (STARTER / path).read_bytes() != data}
    if args.write:
        for relative in sorted(changed):
            path = STARTER / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(output[relative])
        for relative in sorted(obsolete):
            (STARTER / relative).unlink()
    else:
        if changed or obsolete:
            raise SystemExit("Recordings differ: " + ", ".join(sorted(changed | obsolete)))
        print(f"Verified {len(output)} recordings byte for byte")


if __name__ == "__main__":
    main()
