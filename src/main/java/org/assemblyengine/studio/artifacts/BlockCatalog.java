package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.studio.json.Json;

public final class BlockCatalog {
  private static final int LIMIT = 32 * 1024 * 1024;

  private BlockCatalog() {}

  /// Reads the block IDs from a digest-named Engine block list and validates its schema.
  public static List<String> load(Path file) throws IOException {
    return List.copyOf(properties(file).keySet());
  }

  /// Reads each block's state properties from a digest-named Engine block list, by block ID in
  /// order, and validates its schema.
  public static SortedMap<String, BlockProperties> properties(Path file) throws IOException {
    var bytes = verifiedBytes(file);
    try {
      var root =
          Json.parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
      RegistrySchema.validate(root);
      var blocks = new TreeMap<String, BlockProperties>();
      // validate refuses anything that is not an object.
      Json.object(required(Objects.requireNonNull(root), "blocks"))
          .forEach((id, family) -> blocks.put(id, states(required(family, "states"))));
      return Collections.unmodifiableSortedMap(blocks);
    } catch (IllegalArgumentException failure) {
      throw new IOException("Cannot read this block list.", failure);
    }
  }

  private static BlockProperties states(Object states) {
    var values = new LinkedHashMap<String, List<String>>();
    Json.object(required(states, "properties"))
        .forEach((name, allowed) -> values.put(name, strings((List<?>) allowed)));
    var defaults = new LinkedHashMap<String, String>();
    Json.object(required(states, "default"))
        .forEach((name, value) -> defaults.put(name, (String) value));
    return new BlockProperties(values, defaults);
  }

  /// A field that the schema requires, in an object that passed its validation.
  private static Object required(Object object, String name) {
    return Objects.requireNonNull(Json.object(object).get(name), name);
  }

  private static List<String> strings(List<?> values) {
    return values.stream().map(String.class::cast).toList();
  }

  /// Checks that a previously validated list is still present under the same content digest.
  public static void verifyUnchanged(Path file) throws IOException {
    verifiedBytes(file);
  }

  private static byte[] verifiedBytes(Path file) throws IOException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > LIMIT)
      throw new IOException("Block list unavailable.");
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var bytes = input.readNBytes(LIMIT + 1);
      if (bytes.length > LIMIT) throw new IOException("Block list unavailable.");
      var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
      if (!file.getFileName().toString().equals(digest + ".json"))
        throw new IOException("Block list changed.");
      return bytes;
    } catch (NoSuchAlgorithmException failure) {
      throw new IOException("Cannot read this block list.", failure);
    }
  }
}
