package org.assemblyengine.studio.workspace.worldchange;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.Invocation;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;

/// Uses the recorded floor plan's cell and block list shapes, with smaller disposable scopes.
public final class StagedOperationFixture {
  public static final String DIMENSION = "minecraft:overworld";
  public static final String SERVER = "sandbox";
  public static final String FIRST = "r-000000000001";
  public static final String SECOND = "r-000000000002";
  public static final String THIRD = "r-000000000003";
  public static final String FOURTH = "r-000000000004";
  public static final String FIFTH = "r-000000000005";
  public static final String REVERSAL = "r-000000000006";
  private static final String CHUNK = "cells/c.0.0.json";
  private static final Path FLOOR =
      Path.of("src/test/resources/contracts/plan-directory/staged/.ae/plans/p-e97e74ba688be2ce");
  private static final String INDEX = "index/manifest.json";
  // The 27 contiguous writes extend the stone run through the chest and 26 air cells.
  private static final List<Integer> APPLIED_BLOCK_RUNS = List.of(0, 256, 1, 16155, 3, 81893);

  public final Path root;
  public final Path site;
  public final Path config;
  public final WorkspaceEngine engines;

  public StagedOperationFixture(Path temporary) throws IOException {
    root = temporary.toRealPath();
    site = Files.createDirectory(root.resolve("site"));
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    config =
        Files.writeString(
            root.resolve("servers.json"),
            Json.encode(
                Map.of(
                    SERVER,
                    Map.of(
                        "key",
                        "fixture-only",
                        "port",
                        1,
                        "sandbox",
                        true,
                        "sites",
                        List.of(site.toString())))));
    var executable =
        Files.writeString(
            root.resolve("ae"),
            """
            #!/bin/sh
            set -eu
            root=${0%/*}
            if [ "$1" = serve ]; then
              exec python3 -u "$root/compare.py" "$root"
            fi
            [ "$PWD" = "$root/site" ] && [ "$1" = --json ] || exit 2
            printf '%s\\n' "$@" >> "$root/arguments"
            while [ -e "$root/hold" ]; do /bin/sleep 0.02; done
            case "$2:$3:$4" in
              apply:p-*:--dry-run) ;;
              apply:p-*:--servers)
                /bin/cp -R "$root/applied/receipts" "$root/applied/index" . ;;
              check:r-*:--snapshot)
                if [ -f "$root/$3.check" ]; then
                  /bin/cat "$root/$3.check"
                  exit
                fi ;;
              rollback:r-000000000003:--servers|rollback:--stage:r-000000000003)
                /bin/cp -R "$root/reversed/receipts" "$root/reversed/index" . ;;
              rollback:--stage:r-000000000002)
                /bin/cp -R "$root/remaining/receipts" "$root/remaining/index" . ;;
              fetch:snapshot:--servers|fetch:registry:--servers)
                [ -f "$root/$3.reply" ] || exit 2
                /bin/cp -R "$root/$3/." .ae
                /bin/cat "$root/$3.reply"
                exit ;;
              *) exit 2 ;;
            esac
            /bin/cat "$root/reply"
            """);
    assertTrue(executable.toFile().setExecutable(true));
    engines = WorkspaceEngine.fixed(new Engine(executable));
  }

  /// Runs the comparison over the same engine connection as the workspace, with no network.
  public void comparisonReply(Map<String, Object> result) throws IOException {
    Files.writeString(root.resolve("comparison.json"), Json.encode(result));
    Files.writeString(
        root.resolve("compare.py"),
        """
        import json, pathlib, sys
        root = pathlib.Path(sys.argv[1])
        stream = sys.stdin.buffer
        context = dict(generation=0, snapshot=None, registry=None)
        while line := stream.readline():
            length = int(line.split(b':', 1)[1])
            while stream.readline().strip():
                pass
            request = json.loads(stream.read(length))
            method = request['method']
            if method == 'exit':
                break
            if 'id' not in request:
                continue
            response = dict(jsonrpc='2.0', id=request['id'])
            if method == 'initialize':
                response['result'] = {'capabilities': {'positionEncoding': 'utf-16'}}
            elif method == 'ae/elements':
                response['result'] = dict(elements=[], versions={}, stale=True, snapshot=None)
            elif method == 'ae/setContext':
                for key, value in request['params'].items():
                    context[key] = dict(selector=value, origin='stored') if value else None
                context['generation'] += 1
                response['result'] = context
            elif method == 'ae/receipts/compareRollback':
                params = request['params']
                with (root / 'comparisons').open('a') as log:
                    log.write(json.dumps(params) + '\\n')
                result = json.loads((root / 'comparison.json').read_text())
                if result:
                    response['result'] = dict(params, **result)
                else:
                    response['error'] = dict(code=-32601, message='Method not found')
            else:
                response['result'] = None
            data = json.dumps(response).encode()
            sys.stdout.buffer.write(f'Content-Length: {len(data)}\\r\\n\\r\\n'.encode() + data)
            sys.stdout.buffer.flush()
        """);
  }

  public List<Map<String, Object>> comparisons() throws IOException {
    var log = root.resolve("comparisons");
    if (Files.notExists(log)) return List.of();
    return Files.readAllLines(log).stream().map(line -> Json.object(Json.parse(line))).toList();
  }

  public record Plan(String id, List<List<Map<String, Object>>> units) {}

  public Plan savePlan(int count, Integer... stages) throws IOException {
    var cells =
        Json.array(Json.read(FLOOR.resolve(CHUNK))).subList(0, count).stream()
            .map(Json::object)
            .toList();
    int grouped = count - List.of(stages).stream().mapToInt(Integer::intValue).sum() + 1;
    var units = new ArrayList<List<Map<String, Object>>>();
    units.add(cells.subList(0, grouped));
    cells.subList(grouped, count).forEach(cell -> units.add(List.of(cell)));
    var files = new TreeMap<String, String>();
    files.put(CHUNK, Json.encode(cells));
    files.put(
        "order.json",
        Json.encode(
            Map.of(
                "units",
                units.stream()
                    .map(unit -> unit.stream().map(cell -> cell.get("at")).toList())
                    .toList())));
    files.put("registry.json", Files.readString(FLOOR.resolve("registry.json")));
    files.put(
        "stages.json",
        Json.encode(
            new TreeMap<>(
                Map.of(
                    "max_cells",
                        Math.max(
                            stages[0] + grouped - 1,
                            List.of(stages).stream().max(Integer::compareTo).orElseThrow()),
                    "stages", List.of(stages)))));
    var manifest = new TreeMap<>(Json.object(Json.read(FLOOR.resolve("manifest.json"))));
    var info = manifest.remove("info");
    manifest.remove("plan_id");
    var hashes = new TreeMap<String, String>();
    files.forEach((name, contents) -> hashes.put(name, fingerprint(contents)));
    manifest.put("files", hashes);
    String id = "p-" + fingerprint(Json.encode(manifest)).substring(7, 23);
    manifest.put("plan_id", id);
    manifest.put("info", info);
    var plan = site.resolve(".ae/plans").resolve(id);
    for (var file : files.entrySet()) write(plan.resolve(file.getKey()), file.getValue());
    write(plan.resolve("manifest.json"), Json.encode(manifest));
    return new Plan(id, List.copyOf(units));
  }

  public void saveApplied(Plan plan, int... counts) throws IOException {
    saveApplied(site, plan, counts);
  }

  private static void saveApplied(Path store, Plan plan, int... counts) throws IOException {
    var receiptIds = List.of(FIRST, SECOND, THIRD);
    saveIndex(store, receiptIds.get(counts.length - 1));
    int offset = 0;
    for (int stage = 0; stage < counts.length; stage++) {
      var units = plan.units().subList(offset, offset + counts[stage]);
      saveReceipt(store, plan.id(), receiptIds.get(stage), units, "done", stage, null);
      offset += counts[stage];
    }
  }

  public void prepareStagedApply(Plan plan, String snapshot) throws IOException {
    saveApplied(root.resolve("applied"), plan, 10, 10, 7);
    for (var receipt : List.of(FIRST, SECOND, THIRD)) {
      Files.writeString(
          root.resolve(receipt + ".check"),
          """
          {"event":"started","command":"check","receipt_id":"%1$s","snapshot":"%2$s"}
          {"event":"finished","receipt_id":"%1$s","plan_id":"%3$s","verdict":"landed","not_checked":[]}
          """
              .formatted(receipt, snapshot, plan.id()));
    }
    reply(
        """
        {"event":"started","command":"apply","server":"sandbox","plan_id":"%1$s"}
        {"event":"stage_finished","stage":0,"receipt_id":"r-000000000001","path":"receipts/r-000000000001","plan_id":"%1$s","cells":10}
        {"event":"stage_finished","stage":1,"receipt_id":"r-000000000002","path":"receipts/r-000000000002","plan_id":"%1$s","cells":10}
        {"event":"stage_finished","stage":2,"receipt_id":"r-000000000003","path":"receipts/r-000000000003","plan_id":"%1$s","cells":7}
        {"event":"finished","plan_id":"%1$s","cells":27}
        """
            .formatted(plan.id()));
  }

  public void replaceMiddleWithAnotherPlansReceipt(Plan other) throws IOException {
    saveReceipt(site, other.id(), SECOND, other.units(), "done", 0, null);
  }

  public void prepareReversal(Plan plan, boolean all) throws IOException {
    var after = Files.createDirectory(root.resolve("reversed"));
    saveIndex(after, all ? REVERSAL : FOURTH);
    prepareStageReversal(after, plan, THIRD, FOURTH, 20, 27);
    if (all) {
      prepareStageReversal(after, plan, SECOND, FIFTH, 10, 20);
      prepareStageReversal(after, plan, FIRST, REVERSAL, 0, 10);
    }
  }

  public void prepareRemainingReversal(Plan plan) throws IOException {
    var after = root.resolve("remaining");
    saveIndex(after, REVERSAL);
    prepareStageReversal(after, plan, SECOND, FIFTH, 10, 20);
    prepareStageReversal(after, plan, FIRST, REVERSAL, 0, 10);
    reply(
        """
        {"event":"started","command":"rollback","receipt_id":"r-000000000002","server":"sandbox"}
        {"event":"stage_finished","stage":1,"receipt_id":"r-000000000005","rolls_back":"r-000000000002","path":"receipts/r-000000000005","cells":10}
        {"event":"stage_finished","stage":0,"receipt_id":"r-000000000006","rolls_back":"r-000000000001","path":"receipts/r-000000000006","cells":10}
        {"event":"finished","rolls_back":"r-000000000002","cells":20}
        """);
  }

  public void reportLastStageReversed() throws IOException {
    reply(
        """
        {"event":"started","command":"rollback","server":"sandbox","receipt_id":"r-000000000003"}
        {"event":"finished","receipt_id":"r-000000000004","rolls_back":"r-000000000003","path":"receipts/r-000000000004","cells":7}
        """);
  }

  public void reportAllStagesReversed() throws IOException {
    reply(
        """
        {"event":"started","command":"rollback","receipt_id":"r-000000000003","server":"sandbox"}
        {"event":"stage_finished","stage":2,"receipt_id":"r-000000000004","rolls_back":"r-000000000003","path":"receipts/r-000000000004","cells":7}
        {"event":"stage_finished","stage":1,"receipt_id":"r-000000000005","rolls_back":"r-000000000002","path":"receipts/r-000000000005","cells":10}
        {"event":"stage_finished","stage":0,"receipt_id":"r-000000000006","rolls_back":"r-000000000001","path":"receipts/r-000000000006","cells":10}
        {"event":"finished","rolls_back":"r-000000000003","cells":27}
        """);
  }

  private void prepareStageReversal(
      Path after, Plan plan, String apply, String rollback, int first, int end) throws IOException {
    var record = Path.of("receipts", apply, "receipt.json");
    var original = new TreeMap<>(Json.object(Json.read(site.resolve(record))));
    original.put("state", "rolled_back");
    write(after.resolve(record), Json.encode(original));
    var units = plan.units().subList(first, end).reversed().stream().map(List::reversed).toList();
    saveReceipt(after, plan.id(), rollback, units, "done", null, apply);
  }

  private static void saveIndex(Path store, String receipt) throws IOException {
    // Review needs a manifest bound to the current receipt. These cases have no index chunks.
    write(
        store.resolve(INDEX),
        "{\"elements\":{},\"files\":{},\"next_element\":1,\"next_role\":1,\"receipt\":\"%s\",\"roles\":{}}"
            .formatted(receipt));
  }

  private static void saveReceipt(
      Path store,
      String plan,
      String id,
      List<List<Map<String, Object>>> ordered,
      String state,
      Integer stage,
      String reverses)
      throws IOException {
    var key = plan + ":" + id;
    var units =
        ordered.stream()
            .map(unit -> unit.stream().map(cell -> requestCell(cell, reverses != null)).toList())
            .toList();
    int cells = ordered.stream().mapToInt(List::size).sum();
    var request =
        canonical(
            Map.of(
                "dimension",
                DIMENSION,
                "key",
                key,
                "masks",
                Map.of(),
                "not_after_tick",
                100,
                "units",
                units));
    var hash = fingerprint(request);
    var result =
        new TreeMap<>(
            Map.of(
                "cells",
                cells,
                "finished_tick",
                reverses == null ? 10 : 30,
                "id",
                "tx-" + fingerprint(key).substring(7),
                "key",
                key,
                "request",
                hash,
                "state",
                "done",
                "written",
                cells));
    var receipt =
        new TreeMap<>(
            Map.of(
                "index",
                Map.of("after", fingerprint(Files.readString(store.resolve(INDEX)))),
                "kind",
                reverses == null ? "apply" : "rollback",
                "plan_id",
                plan,
                "receipt_id",
                id,
                "request",
                hash,
                "result",
                result,
                "server",
                SERVER,
                "state",
                state));
    if (stage != null) receipt.put("stage", stage);
    if (reverses != null) receipt.put("rolls_back", reverses);
    Path directory = store.resolve("receipts").resolve(id);
    write(directory.resolve("request.json"), request);
    write(directory.resolve("receipt.json"), Json.encode(receipt));
  }

  private static Map<String, Object> requestCell(Map<String, Object> cell, boolean reversing) {
    return new TreeMap<>(
        Map.of(
            "at",
            cell.get("at"),
            "expect",
            cell.get(reversing ? "to" : "from"),
            "write",
            cell.get(reversing ? "from" : "to")));
  }

  /// Keeps commands running until the returned action runs. A command otherwise answers at once,
  /// sometimes before the form that started it has looked whether it still runs.
  public Runnable holdCommands() throws IOException {
    var hold = Files.createFile(root.resolve("hold"));
    return () -> {
      try {
        Files.delete(hold);
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
    };
  }

  public void reply(String events) throws IOException {
    Files.writeString(root.resolve("reply"), events);
    Files.deleteIfExists(root.resolve("arguments"));
  }

  public record Snapshot(String digest, Path tile) {}

  public Snapshot saveAppliedSnapshot() throws IOException {
    return saveSnapshot(site.resolve(".ae"), 20, APPLIED_BLOCK_RUNS);
  }

  public Snapshot saveOriginalSnapshot() throws IOException {
    return saveSnapshot(site.resolve(".ae"), 5, List.of());
  }

  public record Refresh(String manifestDigest, Snapshot storedSnapshot) {}

  public Refresh allowRefresh() throws IOException {
    return allowRefresh(40, List.of());
  }

  public Refresh allowRefreshAfterApply() throws IOException {
    return allowRefresh(20, APPLIED_BLOCK_RUNS);
  }

  public Refresh allowRefreshAfterLastStageReversal() throws IOException {
    // Only the first 20 contiguous positions should still contain the Apply writes.
    return allowRefresh(40, List.of(0, 256, 1, 16148, 3, 81900));
  }

  public Refresh allowRefreshAfterRemainingReversal() throws IOException {
    return allowRefresh(60, List.of());
  }

  public void withholdSnapshotReply() throws IOException {
    Files.delete(root.resolve("snapshot.reply"));
  }

  private Refresh allowRefresh(int tick, List<Integer> runs) throws IOException {
    var snapshot = saveSnapshot(root.resolve("snapshot"), tick, runs);
    var box = new TreeMap<>(Map.of("count_x", 1, "count_z", 1, "cx", 0, "cz", 0));
    String manifest =
        Json.encode(
            new TreeMap<>(
                Map.of(
                    "dimension",
                    DIMENSION,
                    "height",
                    384,
                    "min_y",
                    -64,
                    "tick",
                    tick,
                    "tiles",
                    List.of(new TreeMap<>(Map.of("box", box, "digest", snapshot.digest()))))));
    String manifestId = fingerprint(manifest).substring(7);
    write(root.resolve("snapshot/manifests/" + manifestId + ".json"), manifest);
    String registry = Files.readString(FLOOR.resolve("registry.json"));
    String registryId = fingerprint(registry).substring(7);
    write(root.resolve("registry/registry/" + registryId + ".json"), registry);
    Files.writeString(
        root.resolve("snapshot.reply"),
        """
        {"event":"started","command":"fetch snapshot","server":"sandbox"}
        {"event":"finished","path":".ae/manifests/%s.json"}
        """
            .formatted(manifestId));
    Files.writeString(
        root.resolve("registry.reply"),
        """
        {"event":"started","command":"fetch registry","server":"sandbox"}
        {"event":"finished","path":".ae/registry/%s.json"}
        """
            .formatted(registryId));
    var storedTile =
        new Snapshot(
            snapshot.digest(),
            site.resolve(".ae/snapshots").resolve(snapshot.tile().getFileName()));
    return new Refresh(manifestId, storedTile);
  }

  private Snapshot saveSnapshot(Path store, int tick, List<Integer> runs) throws IOException {
    var baseline =
        FLOOR.resolve(
            "../../snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json");
    var snapshot = new TreeMap<>(Json.object(Json.read(baseline)));
    var chunk = new TreeMap<>(Json.object(Json.array(snapshot.get("chunks")).getFirst()));
    var box = new TreeMap<>(Json.object(snapshot.get("box")));
    box.put("count_x", 1);
    snapshot.put("box", box);
    if (!runs.isEmpty()) chunk.put("runs", runs);
    snapshot.put("chunks", List.of(chunk));
    snapshot.put("tick", tick);
    String json = Json.encode(snapshot);
    String digest = fingerprint(json).substring(7);
    var tile = store.resolve("snapshots/" + digest + ".json");
    write(tile, json);
    return new Snapshot(digest, tile);
  }

  public List<String> arguments() throws IOException {
    var log = root.resolve("arguments");
    return Files.exists(log) ? Files.readAllLines(log) : List.of();
  }

  public Invocation invocation(List<String> arguments) {
    return new Invocation(engines.current().orElseThrow().executable(), site, arguments);
  }

  public List<String> rollbackArguments(String receipt, boolean all) {
    var args = new ArrayList<>(List.of("--json", "rollback"));
    if (all) args.add("--stage");
    args.addAll(List.of(receipt, "--servers", config.toString(), "--server", SERVER));
    return List.copyOf(args);
  }

  public List<String> fetchArguments(String kind) {
    var args =
        new ArrayList<>(
            List.of("--json", "fetch", kind, "--servers", config.toString(), "--server", SERVER));
    if (kind.equals("snapshot"))
      args.addAll(List.of("--dimension", DIMENSION, "--region", "0,0,1,1"));
    return List.copyOf(args);
  }

  private static void write(Path path, String content) throws IOException {
    Files.createDirectories(path.getParent());
    Files.writeString(path, content);
  }

  private static String canonical(Map<String, ?> fields) {
    return Json.encode(new TreeMap<>(fields));
  }

  private static String fingerprint(String json) {
    try {
      return "sha256:"
          + HexFormat.of()
              .formatHex(
                  MessageDigest.getInstance("SHA-256")
                      .digest(json.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }
}
