package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic.SourceRange;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class RepairLocationTest {
  private static final URI FILE = URI.create("file:///site/pier.ae");
  private static final String SOURCE =
      """
      # 🌉
      cells pier {
        box = { min = [1, 1, 1] max = [1, 1, 1] }
        block = "minecraft:stnoe"
      }
      """
          .replace("\n", "\r\n");
  private static final SourceRange PRIMARY = new SourceRange(1, 6, 10);
  private static final SourceRange BLOCK = new SourceRange(3, 10, 27);
  private static final Map<String, Object> DATA =
      Map.of(
          "cause", "unlisted_block",
          "category", "source",
          "name", "pier",
          "facts", List.of(Map.of("name", "block", "value", "minecraft:stnoe")));
  private static final Map<String, Object> RELATED =
      related(FILE.toString(), position(3, 10), position(3, 27));

  @Test
  void diagnosticDescriptionOmitsBothCapturedTexts() {
    var related = new FindingPlace(Path.of("other.ae"), PRIMARY, "Other name", "Other text");
    var details = new LanguageServer.Diagnostic.Evidence(1, "First name", List.of(related), SOURCE);
    assertTrue(details.toString().contains("Other name"));
    assertFalse(details.toString().contains("Other text"));
    assertFalse(details.toString().contains(SOURCE));
  }

  @Test
  void aCheckedLocationBelongsToTheExactSourceItWasReadFrom() {
    var location =
        RepairLocation.checked(FILE, diagnostic(List.of(RELATED)), PRIMARY, SOURCE, null);
    assertEquals(BLOCK, location.range());
    assertTrue(location.matches(SOURCE));
    assertFalse(location.matches(SOURCE + "# later edit"));
    assertFalse(location.matches(SOURCE.replace("\r\n", "\n")));
    assertFalse(location.matches(SOURCE.replace("stnoe", "stone")));
    assertEquals(SOURCE.indexOf("\"minecraft:stnoe\""), BLOCK.offsetIn(SOURCE));
  }

  @Test
  void aWorldRepairRequiresTheSelectedAssemblyAndTheExactLocalSpelling() {
    var world = URI.create("file:///site/bay/pier.ae");
    var data = new HashMap<>(DATA);
    var diagnostic =
        diagnostic(List.of(related(world.toString(), position(3, 10), position(3, 27))));
    diagnostic.put("data", data);
    data.put("name", "bay.pier");
    var assembly = Path.of("bay");
    var checked = RepairLocation.checked(world, diagnostic, PRIMARY, SOURCE, assembly);
    assertEquals(BLOCK, checked.range());
    assertTrue(checked.matches(SOURCE));
    diagnostic.put("range", Map.of("start", position(1, 6), "end", position(1, 10)));
    diagnostic.put("severity", 1L);
    diagnostic.put("message", "Unlisted block");
    assertEquals(
        BLOCK,
        DiagnosticDecoder.decode("bay/pier.ae", null, world, SOURCE, assembly, diagnostic)
            .displayRange());
    for (var file : List.of("east/pier.ae", "bay/assembly.ae", "bay/../east/pier.ae")) {
      assertNull(
          DiagnosticDecoder.decode(file, null, world, SOURCE, assembly, diagnostic)
              .repairLocation(),
          file);
    }
    assertNull(RepairLocation.checked(world, diagnostic, PRIMARY, SOURCE, null));
    assertNull(
        RepairLocation.checked(
            world, diagnostic, PRIMARY, SOURCE.replace("pier", "deck"), assembly));
    for (var name : List.of("east.pier", "pier", "bay.pier.extra", "bay.")) {
      data.put("name", name);
      assertNull(RepairLocation.checked(world, diagnostic, PRIMARY, SOURCE, assembly), name);
    }
  }

  @ParameterizedTest
  @MethodSource("unusableRelatedLocations")
  void ignoresUnusableOptionalEvidence(List<?> related) {
    assertNull(RepairLocation.checked(FILE, diagnostic(related), PRIMARY, SOURCE, null));
  }

  static Stream<List<?>> unusableRelatedLocations() {
    return Stream.of(
        List.of(),
        List.of(RELATED, RELATED),
        List.of(Map.of("message", "The block id the registry does not list.")),
        List.of(related("file:///site/other.ae", position(3, 10), position(3, 27))),
        List.of(related("not a URI", position(3, 10), position(3, 27))),
        List.of(related(FILE.toString(), position(1, 7), position(1, 10))),
        List.of(related(FILE.toString(), position(3, 10), position(3, 10))),
        List.of(related(FILE.toString(), position(3, 10), position(4, 27))),
        List.of(related(FILE.toString(), position(3, 10), position(3, 28))),
        List.of(related(FILE.toString(), position(3, 10), position(3, Long.MAX_VALUE))),
        List.of(related(FILE.toString(), position(3, -1), position(3, 16))),
        List.of(related(FILE.toString(), position(99, 10), position(99, 27))),
        List.of(related(FILE.toString(), Map.of("line", 3L, "character", "10"), position(3, 27))));
  }

  @Test
  void requiresTheStructuredCauseAndBothSourceAnchors() {
    var diagnostic = diagnostic(List.of(RELATED));
    assertNull(RepairLocation.checked(FILE, diagnostic, PRIMARY, null, null));
    assertNull(
        RepairLocation.checked(FILE, diagnostic, PRIMARY, SOURCE.replace("stnoe", "stone"), null));
    assertNull(
        RepairLocation.checked(FILE, diagnostic, PRIMARY, SOURCE.replace("pier", "deck"), null));
    diagnostic.put("code", "AE3001");
    assertNull(RepairLocation.checked(FILE, diagnostic, PRIMARY, SOURCE, null));
    diagnostic.put("code", "AE5001");
    var data = new HashMap<>(DATA);
    data.put("cause", "invalid_state");
    diagnostic.put("data", data);
    assertNull(RepairLocation.checked(FILE, diagnostic, PRIMARY, SOURCE, null));
    data.put("cause", "unlisted_block");
    data.put("root", Map.of("code", "AE3001"));
    assertNull(RepairLocation.checked(FILE, diagnostic, PRIMARY, SOURCE, null));
    data.remove("root");
    data.remove("facts");
    assertNull(RepairLocation.checked(FILE, diagnostic, PRIMARY, SOURCE, null));
  }

  @Test
  void utf16RangesCannotSplitASupplementaryCharacterOrIncludeCrLf() {
    assertEquals(-1, new SourceRange(0, 3, 4).offsetIn(SOURCE));
    assertEquals(-1, new SourceRange(0, 2, 3).offsetIn(SOURCE));
    assertEquals(-1, new SourceRange(0, 2, 5).offsetIn(SOURCE));
    assertEquals(2, new SourceRange(0, 2, 4).offsetIn(SOURCE));
  }

  @Test
  void savedSourceReadIsBoundedAndPreservesStrictUtf8(@TempDir Path site) throws Exception {
    var file = Path.of("pier.ae");
    assertNull(DiagnosticDecoder.readRepairText(site, file));
    String withBom = "\uFEFF" + SOURCE;
    Files.writeString(site.resolve(file), withBom);
    assertEquals(withBom, DiagnosticDecoder.readRepairText(site, file));
    Files.writeString(site.resolve(file), SOURCE.replace("\r\n", "\r"));
    assertNull(DiagnosticDecoder.readRepairText(site, file));
    Files.write(site.resolve(file), new byte[] {(byte) 0xc3, 0x28});
    assertNull(DiagnosticDecoder.readRepairText(site, file));
    Files.writeString(site.resolve(file), "#" + " ".repeat(1024 * 1024));
    assertNull(DiagnosticDecoder.readRepairText(site, file));
  }

  private static Map<String, Object> diagnostic(List<?> related) {
    return new HashMap<>(Map.of("code", "AE5001", "data", DATA, "relatedInformation", related));
  }

  private static Map<String, Object> related(String uri, Object start, Object end) {
    return Map.of(
        "location",
        Map.of("uri", uri, "range", Map.of("start", start, "end", end)),
        "message",
        "Any wording is allowed.");
  }

  private static Map<String, Long> position(long line, long column) {
    return Map.of("line", line, "character", column);
  }
}
