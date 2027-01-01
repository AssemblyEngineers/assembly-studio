package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.studio.json.Json;

/// Saves the snapshot a fetch would take after some cells changed, as the Engine stores it.
public final class BuiltSnapshots {
  /// A cell that holds `block` with no properties from now on.
  public record Block(long x, long y, long z, String block) {}

  private BuiltSnapshots() {}

  /// The cells a plan leaves behind it.
  public static List<Block> of(Path site, String plan) {
    return blocks(PlanCellFiles.read(site.resolve(".ae/plans").resolve(plan)));
  }

  public static List<Block> of(WorldFormat world, String plan) {
    return blocks(PlanCellFiles.read(world, plan));
  }

  private static List<Block> blocks(PlanCellFiles.Result plan) {
    return plan.cells().stream()
        .map(change -> {
          if (change.to() != null && !change.to().properties().isEmpty())
            throw new IllegalStateException("This helper writes no block state: " + change);
          return new Block(
              change.x(),
              change.y(),
              change.z(),
              change.to() == null ? "minecraft:air" : change.to().block());
        })
        .toList();
  }

  /// The digest of the new snapshot: `before` with `blocks` in it.
  public static String save(Path site, String before, List<Block> blocks) throws IOException {
    return saveIn(site.resolve(".ae/snapshots"), before, blocks);
  }

  public static String save(WorldFormat world, String before, List<Block> blocks)
      throws IOException {
    return saveIn(ArtifactScope.world(world).snapshots(), before, blocks);
  }

  private static String saveIn(Path snapshots, String before, List<Block> blocks)
      throws IOException {
    var snapshot =
        new TreeMap<>(
            Json.object(Json.parse(Files.readString(snapshots.resolve(before + ".json")))));
    var changed = new HashMap<List<Long>, String>();
    for (var block : blocks) changed.put(List.of(block.x(), block.y(), block.z()), block.block());
    long minY = (Long) snapshot.get("min_y");
    var chunks = new ArrayList<>();
    for (var item : (List<?>) snapshot.get("chunks"))
      chunks.add(chunk(Json.object(item), minY, changed));
    if (!changed.isEmpty())
      throw new IllegalStateException("Cells outside the snapshot: " + changed.keySet());
    snapshot.put("chunks", chunks);
    snapshot.put("tick", (Long) snapshot.get("tick") + 1);
    byte[] bytes = Json.encode(snapshot).getBytes(StandardCharsets.UTF_8);
    var digest = digest(bytes);
    Files.write(snapshots.resolve(digest + ".json"), bytes);
    return digest;
  }

  private static Map<String, Object> chunk(
      Map<String, Object> chunk, long minY, Map<List<Long>, String> changed) {
    var at = (List<?>) chunk.get("chunk");
    var palette = new ArrayList<Object>((List<?>) chunk.get("palette"));
    var cells = new ArrayList<Integer>();
    var runs = (List<?>) chunk.get("runs");
    for (int i = 0; i < runs.size(); i += 2)
      for (long n = 0; n < (Long) runs.get(i + 1); n++)
        cells.add(Math.toIntExact((Long) runs.get(i)));
    for (int i = 0; i < cells.size(); i++) {
      var block =
          changed.remove(
              List.of(
                  (Long) at.get(0) * 16 + i % 16,
                  minY + i / 256,
                  (Long) at.get(1) * 16 + i / 16 % 16));
      if (block == null) continue;
      var entry = Map.of("block", block, "properties", Map.of());
      if (!palette.contains(entry))
        palette.add(new TreeMap<>(Map.of("block", block, "properties", Map.of())));
      cells.set(i, palette.indexOf(entry));
    }
    // The Engine lists a palette in the order its cells first use each entry.
    var used = new ArrayList<Object>();
    var encoded = new ArrayList<Long>();
    for (int i = 0, end = 0; i < cells.size(); i = end) {
      while (end < cells.size() && cells.get(end).equals(cells.get(i))) end++;
      var entry = palette.get(cells.get(i));
      if (!used.contains(entry)) used.add(entry);
      encoded.add((long) used.indexOf(entry));
      encoded.add((long) (end - i));
    }
    var result = new LinkedHashMap<>(chunk);
    result.put("palette", used);
    result.put("runs", encoded);
    return result;
  }

  private static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }
}
