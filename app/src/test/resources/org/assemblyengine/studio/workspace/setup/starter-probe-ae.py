#!/usr/bin/env python3
"""A local stdio fixture. All its files live beside the executable."""

import json
import os
from pathlib import Path
import sys
import time


def receive():
    headers = {}
    while True:
        line = sys.stdin.buffer.readline()
        if not line:
            sys.exit(0)
        if not line.strip():
            break
        name, value = line.split(b":", 1)
        headers[name.lower()] = value
    return json.loads(sys.stdin.buffer.read(int(headers[b"content-length"])))


def send(request_id, **body):
    payload = json.dumps(dict(jsonrpc="2.0", id=request_id, **body)).encode()
    sys.stdout.buffer.write(f"Content-Length: {len(payload)}\r\n\r\n".encode() + payload)
    sys.stdout.buffer.flush()


def placement_column(column, obstructed):
    if column["minY"] != column["maxY"]:
        return dict(column, status="sturdy", y=63, block="minecraft:stone")
    if obstructed and (column["x"], column["z"]) == (-3, -3):
        return dict(column, status="blocked", y=column["maxY"], block="minecraft:oak_log")
    return dict(column, status="clear")


def answer(params, mode):
    if mode.startswith("placement-"):
        obstructed = mode != "placement-clear"
        columns = [placement_column(column, obstructed) for column in params["columns"]]
    else:
        columns = [dict(column, status="sturdy", y=column["maxY"], block="minecraft:stone")
                   for column in params["columns"]]
    return {
        "snapshot": params["snapshot"],
        "registry": params["registry"],
        "dimension": "minecraft:overworld",
        "columns": columns,
        "blocks": [dict(id=block, listed=True) for block in params["blockIds"]],
    }


def serve(mode, log, first):
    while True:
        message = receive()
        log.write(json.dumps(message) + "\n")
        method, request_id = message["method"], message.get("id")
        if mode == "hold:" + method or (mode == "ignore-shutdown" and method == "shutdown"):
            continue
        if method == "initialize":
            if mode == "slow-both":
                time.sleep(1.8)
            send(request_id, result={"capabilities": {}})
        # Leave the connection's normal element refresh unanswered. The probe needs no check.
        elif method == "ae/scene/probeColumns":
            if mode == "crash" and first:
                sys.exit(23)
            if mode == "unsupported":
                send(request_id, error={"code": -32601, "message": "Method not found"})
                continue
            if mode == "ignore-shutdown":
                continue
            if mode == "slow-both":
                time.sleep(1.8)
            if mode == "placement-change-site":
                Path("main/assembly.ae").write_text("# Edited\n")
            result = answer(message["params"], mode)
            if mode == "malformed":
                result["snapshot"] = "sha256:" + "0" * 64
            send(request_id, result=result)
        elif method == "shutdown":
            send(request_id, result=None)
        elif method == "exit":
            return


def main():
    assert sys.argv[1:] == ["serve"]
    log_path = Path(__file__).with_name("wire.jsonl")
    mode = log_path.with_name("mode").read_text()
    first = not log_path.exists()
    with log_path.open("a", buffering=1) as log:
        log.write(json.dumps(dict(pid=os.getpid(), cwd=os.getcwd(), tz=os.environ.get("TZ"))) + "\n")
        serve(mode, log, first)


if __name__ == "__main__":
    main()
