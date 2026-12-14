package org.assemblyengine.studio.artifacts;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

class ArtifactJsonTest {
  @TempDir Path temporary;

  @TestFactory
  Stream<DynamicTest> pinnedCanonicalValues() throws Exception {
    return cases("values").stream()
        .map(directory ->
            DynamicTest.dynamicTest(
                directory.getFileName().toString(),
                () -> {
                  Path input = temporary.resolve("value.json");
                  Files.write(input, bytes(directory, "canonical"));
                  if (directory.getFileName().toString().startsWith("depth-512")) {
                    // Studio's resource ceiling is stricter than the Engine value depth limit.
                    assertThrows(ArtifactJson.LimitException.class, () -> ArtifactJson.read(input));
                  } else {
                    assertDoesNotThrow(() -> ArtifactJson.parse(ArtifactJson.read(input)));
                  }
                }));
  }

  @TestFactory
  Stream<DynamicTest> pinnedRefusals() throws Exception {
    return cases("refuse").stream()
        .map(directory ->
            DynamicTest.dynamicTest(
                directory.getFileName().toString(),
                () -> {
                  Path input = temporary.resolve("refused.json");
                  Files.write(input, bytes(directory, "input"));
                  String name = directory.getFileName().toString();
                  if (name.startsWith("utf8-")) {
                    assertThrows(CharacterCodingException.class, () -> ArtifactJson.read(input));
                  } else if (name.startsWith("depth-513")) {
                    assertThrows(ArtifactJson.LimitException.class, () -> ArtifactJson.read(input));
                  } else {
                    assertThrows(
                        IllegalArgumentException.class,
                        () -> ArtifactJson.parse(ArtifactJson.read(input)));
                  }
                }));
  }

  private static List<Path> cases(String kind) throws Exception {
    Path root =
        Path.of(ArtifactJsonTest.class.getResource("/contracts/canonical-json/" + kind).toURI());
    try (var entries = Files.list(root)) {
      return entries.filter(Files::isDirectory).sorted().toList();
    }
  }

  private static byte[] bytes(Path directory, String basename) throws IOException {
    Path raw = directory.resolve(basename + ".json");
    if (Files.exists(raw)) return Files.readAllBytes(raw);
    return HexFormat.of()
        .parseHex(Files.readString(directory.resolve(basename + ".hex")).replaceAll("\\s", ""));
  }
}
