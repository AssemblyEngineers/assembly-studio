package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BlockCatalogTest {
  @TempDir Path folder;

  @Test
  void demoBlockListMatchesEveryBundledPlanRegistry() throws Exception {
    var demo = Path.of("demo");
    var name = "neotrains-east";
    Path catalog;
    try (var files = Files.list(demo.resolve("block-lists").resolve(name))) {
      var catalogs = files.toList();
      assertEquals(1, catalogs.size());
      catalog = catalogs.getFirst();
    }
    assertEquals(10, BlockCatalog.load(catalog).size());
    var recorded = Json.read(catalog);
    try (var plans = Files.list(demo.resolve("sites").resolve(name).resolve(".ae/plans"))) {
      var bundled = plans.toList();
      assertEquals(2, bundled.size());
      for (var plan : bundled) assertEquals(recorded, Json.read(plan.resolve("registry.json")));
    }
  }

  @Test
  void validDigestDoesNotExcuseInvalidSchemaOrEncoding() throws Exception {
    var validSchema =
        """
        {"game":"\u00ff","mods":{"minecraft":"1.20.1"},"blocks":{
          "minecraft:stone":{"mod":"minecraft","states":{"default":{},"properties":{}},
          "traits":{"block_entity":false}}
        }}
        """;
    BlockCatalog.load(writeDigestNamed(validSchema.getBytes(StandardCharsets.UTF_8)));
    for (var data : new String[] {"[]", "{}", validSchema}) {
      var file = writeDigestNamed(data.getBytes(StandardCharsets.ISO_8859_1));
      assertThrows(IOException.class, () -> BlockCatalog.load(file));
    }
  }

  private Path writeDigestNamed(byte[] content) throws Exception {
    var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    return Files.write(folder.resolve(digest + ".json"), content);
  }
}
