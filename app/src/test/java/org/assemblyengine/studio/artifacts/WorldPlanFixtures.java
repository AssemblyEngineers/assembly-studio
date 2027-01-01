package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// A one-cell world plan with a checked directory and manifest, for tests of the command adapters.
public final class WorldPlanFixtures {
  private static final String HASH = "sha256:" + "a".repeat(64);
  private static final Path REGISTRY =
      Path.of(
          "src/test/resources/contracts/plan-directory/one-box/.ae/plans/p-49bcd844612d72ac/registry.json");

  private WorldPlanFixtures() {}

  /// A completed Apply for the plan catalog. Only the record is read, not the requested cells.
  public static void recordApply(WorldFormat world, String plan, long finishedTick)
      throws IOException {
    var directory = RecordFixtures.apply(world.root().resolve("staging"), 1, 1);
    var request = directory.resolve("request.json");
    var file = directory.resolve("receipt.json");
    var fields = new HashMap<>(Json.object(Json.read(file)));
    String key = plan + ":" + RecordFixtures.id(1);
    Files.writeString(request, Files.readString(request).replace("p-0123456789abcdef", plan));
    String fingerprint = RecordReader.fingerprint(request);
    fields.put("plan_id", plan);
    fields.put("request", fingerprint);
    fields.put("format", 2L);
    fields.put("world", world.world());
    fields.put("assembly", world.assembly());
    fields.put(
        "result",
        Map.of(
            "cells",
            1L,
            "finished_tick",
            finishedTick,
            "id",
            RecordReader.transactionId(key),
            "key",
            key,
            "request",
            fingerprint,
            "state",
            "done",
            "written",
            1L));
    Files.writeString(file, CanonicalJson.encode(fields));
    var history = Files.createDirectories(ArtifactScope.world(world).receipts());
    Files.move(directory, history.resolve(directory.getFileName()));
  }

  public static String current(Path root) throws IOException {
    return current(root, "hall", "bay");
  }

  public static String current(Path root, String world, String assembly) throws IOException {
    return writePlan(
        root.resolve(".ae-world/plans"),
        false,
        assembly + ".floor",
        "minecraft:overworld",
        false,
        false,
        false,
        world,
        assembly);
  }

  static String writePlan(
      Path plans,
      boolean imported,
      String owner,
      String dimension,
      boolean staged,
      boolean conflict,
      boolean blocking)
      throws IOException {
    return writePlan(plans, imported, owner, dimension, staged, conflict, blocking, "hall", "bay");
  }

  private static String writePlan(
      Path plans,
      boolean imported,
      String owner,
      String dimension,
      boolean staged,
      boolean conflict,
      boolean blocking,
      String world,
      String assembly)
      throws IOException {
    String prefix = imported ? "" : assembly + ".";
    var folder = Files.createDirectories(plans.resolve("staging"));
    Files.createDirectory(folder.resolve("cells"));
    Files.copy(REGISTRY, folder.resolve("registry.json"));
    var air = Map.of("block", "minecraft:air", "properties", Map.of());
    var stone = Map.of("block", "minecraft:stone", "properties", Map.of());
    var cell =
        Map.of(
            "at",
            List.of(0L, 0L, 0L),
            "kind",
            "write",
            "from",
            air,
            "to",
            stone,
            "owner",
            Map.of("element", owner, "role", "sample:base"),
            "co_owners",
            List.of(prefix + "other"));
    Files.writeString(folder.resolve("cells/c.0.0.json"), CanonicalJson.encode(List.of(cell)));
    Files.writeString(folder.resolve("order.json"), "{\"units\":[[[0,0,0]]]}");
    var files = new HashMap<String, String>();
    if (staged) {
      var second = new HashMap<>(cell);
      second.put("at", List.of(1L, 0L, 0L));
      Files.writeString(
          folder.resolve("cells/c.0.0.json"), CanonicalJson.encode(List.of(cell, second)));
      Files.writeString(folder.resolve("order.json"), "{\"units\":[[[0,0,0]],[[1,0,0]]]}");
      Files.writeString(folder.resolve("stages.json"), "{\"max_cells\":1,\"stages\":[1,1]}");
      files.put("stages.json", RecordReader.fingerprint(folder.resolve("stages.json")));
    }
    if (conflict) {
      var contenders =
          Map.of(
              "at",
              List.of(1L, 0L, 0L),
              "kind",
              "conflict",
              "elements",
              List.of(prefix + "floor", prefix + "other"));
      Files.writeString(
          folder.resolve("cells/c.0.0.json"), CanonicalJson.encode(List.of(cell, contenders)));
    }
    for (String name : List.of("cells/c.0.0.json", "order.json", "registry.json"))
      files.put(name, RecordReader.fingerprint(folder.resolve(name)));
    var fields = new HashMap<String, Object>();
    fields.put("blocking", blocking);
    fields.put("dimension", dimension);
    fields.put("elements", List.of(prefix + "floor", prefix + "other"));
    fields.put("roles", Map.of("sample:base", Map.of("scoped", false, "class", "body")));
    fields.put("model", HASH);
    fields.put("files", files);
    fields.put("data_files", List.of(imported ? "data/shape.bin" : assembly + "/data/shape.bin"));
    if (!imported) fields.putAll(Map.of("format", 2L, "world", world, "assembly", assembly));
    String id =
        "p-"
            + ArtifactSha256.hexDigest(
                    CanonicalJson.encode(fields).getBytes(StandardCharsets.UTF_8))
                .substring(0, 16);
    fields.put("info", Map.of("snapshot", HASH, "engine", Map.of("build", HASH)));
    fields.put("plan_id", id);
    Files.writeString(folder.resolve("manifest.json"), CanonicalJson.encode(fields));
    Files.move(folder, folder.resolveSibling(id));
    return id;
  }
}
