import json
import pathlib
import sys


root = pathlib.Path(__file__).parent


def load(path):
    return json.loads(path.read_text())


def log(name, value):
    with (root / name).open("a") as output:
        output.write(json.dumps(value) + "\n")


def mode(name):
    path = root / name
    return path.read_text() if path.exists() else ""


def fetch(argv):
    kind, config, server = argv[2], pathlib.Path(argv[4]), argv[6]
    log("fetch-calls", argv)
    assert server in load(config)
    if kind == "registry" and mode("registry") == "fail":
        return 1
    print(json.dumps(dict(event="started", command=f"fetch {kind}", server=server)))
    stored = load(root / "stored")
    if kind == "snapshot":
        assert argv[7] == "--dimension" and argv[8] in ("minecraft:overworld", "overworld")
        assert argv[9:11] == ["--region", "0,0,1,1"]
        behavior = mode("snapshot")
        reused = "--resume" in argv or behavior == "reuse"
        observed = ("live" if server == "sandbox" else "sandbox") if reused else server
        path = f".ae/manifests/{stored[observed]}.json"
        tile = load(pathlib.Path(path))["tiles"][0]
        print(json.dumps(dict(event="progress", done=1, total=1, box=tile["box"],
                              path=f'.ae/snapshots/{tile["digest"]}.json', reused=reused)))
        if behavior == "change-config":
            config.write_text(config.read_text() + "\n")
    else:
        assert kind == "registry"
        path = f'.ae/registry/{stored["registry"]}.json'
    assert pathlib.Path(path).is_file()
    print(json.dumps(dict(event="finished", path=path)))
    return 0


def reply(request, result):
    body = json.dumps(dict(jsonrpc="2.0", id=request["id"], result=result)).encode()
    sys.stdout.buffer.write(f"Content-Length: {len(body)}\r\n\r\n".encode() + body)
    sys.stdout.buffer.flush()


def compare(params):
    log("comparison-calls", params)
    # Like the Engine, the local store can resolve either digest regardless of the receipt server.
    manifest = load(pathlib.Path(f'.ae/manifests/{params["snapshot"]}.json'))
    dimension = mode("comparison-dimension") or manifest["dimension"]
    result = dict(params, outcome="compared", dimension=dimension,
                  tick=manifest["tick"], compared=1, different=0, left=0, examples=[])
    if mode("comparison") == "switch-snapshot":
        other = "live" if params["server"] == "sandbox" else "sandbox"
        result["snapshot"] = load(root / "stored")[other]
    return result


def serve():
    stream = sys.stdin.buffer
    while line := stream.readline():
        length = int(line.split(b":", 1)[1])
        while stream.readline().strip():
            pass
        request = json.loads(stream.read(length))
        method = request["method"]
        if method == "exit":
            break
        if "id" not in request:
            continue
        if method == "initialize":
            log("roots", request["params"]["rootUri"])
            result = dict(capabilities=dict(positionEncoding="utf-16"))
        elif method == "ae/elements":
            result = dict(elements=[], versions={}, stale=True, snapshot=None)
        elif method == "ae/receipts/compareRollback":
            result = compare(request["params"])
        else:
            result = None
        reply(request, result)


if sys.argv[1:] == ["serve"]:
    serve()
else:
    sys.exit(fetch(sys.argv[1:]))
