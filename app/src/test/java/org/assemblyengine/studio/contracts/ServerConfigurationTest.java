package org.assemblyengine.studio.contracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServerConfigurationTest {
  @TempDir Path directory;
  private static final String SECRET = "syntheticSecret987";

  private Path file(String content) throws Exception {
    Path path = directory.resolve("servers.json");
    Files.writeString(path, content, StandardCharsets.UTF_8);
    return path;
  }

  private String entry(String port, String sites) {
    return "{\"key\":\""
        + SECRET
        + "\",\"port\":"
        + port
        + ",\"sandbox\":true,\"sites\":"
        + sites
        + "}";
  }

  @Test
  void acceptsMetadataAndPreservesPathsWithoutCredentials() throws Exception {
    // Synthetic data follows the pinned Engine servers schema and snapshot-store fixture shape.
    var configuration =
        ServerConfiguration.read(
            file(
                "{\"z\":"
                    + entry("65535", "[\"C:\\\\site\"]")
                    + ",\"a\":"
                    + entry("1", "[\"/site\"]")
                    + "}\n"));
    assertEquals(
        java.util.List.of("a", "z"),
        configuration.servers().stream().map(ServerConfiguration.Server::name).toList());
    assertEquals("C:\\site", configuration.servers().get(1).sites().get(0));
    assertFalse(configuration.toString().contains(SECRET));
    assertThrows(UnsupportedOperationException.class, () -> configuration.servers().clear());
    assertThrows(
        UnsupportedOperationException.class, () -> configuration.servers().get(0).sites().clear());
    assertTrue(ServerConfiguration.read(file("{}")).servers().isEmpty());
  }

  @Test
  void rejectsSchemaAndJsonWithoutLeakingSecrets() throws Exception {
    for (String input :
        java.util.List.of(
            "{\"a\":" + entry("0", "[\"/site\"]") + "}",
            "{\"a\":" + entry("65536", "[\"/site\"]") + "}",
            "{\"a\":" + entry("1.0", "[\"/site\"]") + "}",
            "{\"A\":" + entry("1", "[\"/site\"]") + "}",
            "{\"a\":" + entry("1", "[]") + "}",
            "{\"a\":" + entry("1", "[\"relative\"]") + "}",
            "{\"a\":" + entry("1", "[\"/x\",\"/x\"]") + "}",
            "{\"a\":{\"key\":\"" + SECRET + "\"}}",
            "{\"a\":" + entry("1", "[\"/x\"]").replace("true", "false,\"extra\":1") + "}",
            "{\"a\":" + entry("1", "[\"/x\"]") + ",\"a\":{}}",
            "{\"key\":\"" + SECRET + "\"")) {
      var failure =
          assertThrows(
              ServerConfiguration.ReadException.class, () -> ServerConfiguration.read(file(input)));
      assertFalse(failure.toString().contains(SECRET));
      assertNull(failure.getCause());
    }
  }

  @Test
  void rejectsMalformedUtf8LargeAndSymlink() throws Exception {
    Path path = directory.resolve("bad");
    Files.write(path, new byte[] {(byte) 0xc3, (byte) 0x28});
    assertEquals(
        ServerConfiguration.Reason.INVALID_UTF8,
        assertThrows(ServerConfiguration.ReadException.class, () -> ServerConfiguration.read(path))
            .reason());
    Files.write(path, new byte[1024 * 1024 + 1]);
    assertEquals(
        ServerConfiguration.Reason.TOO_LARGE,
        assertThrows(ServerConfiguration.ReadException.class, () -> ServerConfiguration.read(path))
            .reason());
    Path link = directory.resolve("link");
    Files.createSymbolicLink(link, path);
    assertEquals(
        ServerConfiguration.Reason.NOT_REGULAR,
        assertThrows(ServerConfiguration.ReadException.class, () -> ServerConfiguration.read(link))
            .reason());
  }

  @Test
  void readsPinnedEngineFixtures() throws Exception {
    for (String name :
        java.util.List.of("servers", "servers-repeated-name", "servers-repeated-site")) {
      try (var input = getClass().getResourceAsStream("/contracts/servers/" + name + ".json")) {
        assertNotNull(input);
        Path path = directory.resolve(name + ".json");
        Files.copy(input, path);
        if (name.equals("servers")) assertFalse(ServerConfiguration.read(path).servers().isEmpty());
        else
          assertThrows(
              ServerConfiguration.ReadException.class, () -> ServerConfiguration.read(path));
      }
    }
  }

  @Test
  void rejectsAdditionalMalformedValuesAndMissingPaths() throws Exception {
    for (String input :
        java.util.List.of(
            "{\"a\":" + entry("1", "[\"/x\"]").replace(SECRET, "bad key") + "}",
            "{\"a\":" + entry("\"1\"", "[\"/x\"]") + "}",
            "{\"a\":" + entry("1", "[\"/x\"]").replace("true", "null") + "}",
            "{\"a\":" + entry("1", "[\"/x\"]") + "} trailing")) {
      var error =
          assertThrows(
              ServerConfiguration.ReadException.class, () -> ServerConfiguration.read(file(input)));
      assertFalse(error.toString().contains(SECRET));
    }
    assertThrows(
        ServerConfiguration.ReadException.class,
        () -> ServerConfiguration.read(directory.resolve("missing")));
    assertEquals(
        ServerConfiguration.Reason.NOT_REGULAR,
        assertThrows(
                ServerConfiguration.ReadException.class, () -> ServerConfiguration.read(directory))
            .reason());
  }

  @Test
  void validatesEngineUnicodeValuesInSitePaths() throws Exception {
    // Build JSON escapes at runtime to avoid Java's source-level Unicode escape processing.
    String escaped = "\\" + "u";
    var valid =
        ServerConfiguration.read(
            file("{\"a\":" + entry("1", "[\"/" + escaped + "d83d" + escaped + "de00\"]") + "}"));
    assertEquals("/😀", valid.servers().get(0).sites().get(0));
    for (String code : java.util.List.of("d83d", "de00")) {
      var error =
          assertThrows(
              ServerConfiguration.ReadException.class,
              () ->
                  ServerConfiguration.read(
                      file("{\"a\":" + entry("1", "[\"/" + escaped + code + "\"]") + "}")));
      assertEquals(ServerConfiguration.Reason.INVALID_SCHEMA, error.reason());
      assertFalse(error.toString().contains(SECRET));
      assertNull(error.getCause());
    }
  }
}
