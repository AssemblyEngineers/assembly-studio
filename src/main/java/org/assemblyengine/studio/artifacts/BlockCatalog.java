package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.assemblyengine.studio.json.Json;

public final class BlockCatalog {
  private static final int LIMIT = 32 * 1024 * 1024;

  private BlockCatalog() {}

  /// Reads the block IDs from a digest-named Engine block list and validates its schema.
  public static List<String> load(Path file) throws IOException {
    var bytes = verifiedBytes(file);
    try {
      var root =
          Json.parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
      RegistrySchema.validate(root);
      return Json.object(Json.object(root).get("blocks")).keySet().stream().sorted().toList();
    } catch (IllegalArgumentException failure) {
      throw new IOException("Cannot read this block list.", failure);
    }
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
