package org.assemblyengine.studio.artifacts;

import java.io.IOException;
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

  public static List<String> load(Path file) throws IOException {
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > LIMIT)
      throw new IOException("Block list unavailable.");
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var bytes = input.readNBytes(LIMIT + 1);
      var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
      if (bytes.length > LIMIT || !file.getFileName().toString().equals(digest + ".json"))
        throw new IOException("Block list changed.");
      var root = Json.object(Json.parse(new String(bytes, StandardCharsets.UTF_8)));
      RegistrySchema.validate(root);
      return Json.object(root.get("blocks")).keySet().stream().sorted().toList();
    } catch (NoSuchAlgorithmException | IllegalArgumentException failure) {
      throw new IOException("Cannot read this block list.", failure);
    }
  }
}
