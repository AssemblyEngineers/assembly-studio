package org.assemblyengine.studio.quality;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/// Studio works with any extension, so what it ships names no particular one. Comments and texts
/// count as much as code: either one can lead the next change to treat that extension as special.
final class ExtensionNamesTest {
  /// No word boundaries, so class and method names are read as well as ids and prose. The two words
  /// of the third name may be parted by what parts them in an id, or by a line that a comment or a
  /// joined string goes on over.
  private static final Pattern NAMES =
      Pattern.compile(
          "earthworks?|roadways?|urban(?:[\\s_.+/*\"-]|\\\\n)*infrastructures?",
          Pattern.CASE_INSENSITIVE);

  private static final List<String> SHIPPED =
      List.of("studio-api/src/main", "studio-testkit/src/main", "app/src/main", "src/main");

  @Test
  void mainSourceNamesNoRealExtension() throws IOException {
    var root = Path.of(System.getProperty("studio.root"));
    var found = new ArrayList<String>();
    for (var folder : SHIPPED) {
      assertTrue(Files.isDirectory(root.resolve(folder)), folder);
      try (var files = Files.walk(root.resolve(folder))) {
        for (var file : files.filter(Files::isRegularFile).sorted().toList()) {
          var path = root.relativize(file).toString();
          // Every byte is a character here, so a resource that is not text cannot fail the read.
          var text = Files.readString(file, StandardCharsets.ISO_8859_1);
          NAMES.matcher(path).results().forEach(match -> found.add(path + ": in its path"));
          NAMES
              .matcher(text)
              .results()
              .forEach(match -> {
                var line = text.substring(0, match.start()).split("\n", -1).length;
                found.add(path + ":" + line + ": " + match.group());
              });
        }
      }
    }
    assertEquals("", String.join("\n", found), "Use a made-up component instead");
  }

  @Test
  void namesAreFoundAsIdsClassesAndProseWriteThem() {
    for (var text :
        List.of(
            "data/stores/earthworks",
            "EarthworksModule",
            "Earthworks' host test",
            "roadways.studio",
            "RoadwayTools",
            "urban_infrastructure",
            "urban-infrastructure",
            "UrbanInfrastructure",
            "Urban\n  /// Infrastructure",
            "\"Urban \"\n    + \"Infrastructure\"")) assertTrue(NAMES.matcher(text).find(), text);
  }
}
