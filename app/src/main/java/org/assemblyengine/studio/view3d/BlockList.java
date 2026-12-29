package org.assemblyengine.studio.view3d;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.json.Json;
import org.jspecify.annotations.Nullable;

/// The properties each block takes where nothing says, from a block list a site stores, which is
/// how the engine places a block that a kit writes with fewer of them. A block state file has no
/// part for a wall with no properties, and no variant for a stair that only says where it faces.
final class BlockList {
  private final @Nullable Path file;
  private final Map<String, @Nullable Object> blocks;

  private BlockList(@Nullable Path file, Map<String, @Nullable Object> blocks) {
    this.file = file;
    this.blocks = blocks;
  }

  /// The list at `file`, or one with no blocks when there is no file or it can't be read, which
  /// leaves every block as it is written. `known` is returned when it is that file's already, since
  /// a stored list is named by its contents and never changes.
  static BlockList read(@Nullable Path file, @Nullable BlockList known) {
    if (known != null && Objects.equals(known.file, file)) return known;
    try {
      if (file != null) {
        var list = Json.object(Objects.requireNonNull(Json.read(file)));
        return new BlockList(file, Json.object(Objects.requireNonNull(list.get("blocks"))));
      }
    } catch (RuntimeException unreadable) {
      // The file is checked where the site's inputs are chosen.
    }
    return new BlockList(null, Map.of());
  }

  /// Whether a list was read and it has no `block`. With no list, nothing is known to be missing.
  boolean lacks(String block) {
    return file != null && !blocks.containsKey(block);
  }

  /// `written` over the defaults of `block`.
  Map<String, String> complete(String block, Map<String, String> written) {
    if (!(blocks.get(block) instanceof Map<?, ?> listed)) return written;
    var complete = new LinkedHashMap<String, String>();
    var states = Json.object(Objects.requireNonNull(Json.object(listed).get("states")));
    Json.object(Objects.requireNonNull(states.get("default")))
        .forEach((name, value) -> complete.put(name, String.valueOf(value)));
    complete.putAll(written);
    return complete;
  }
}
