package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiagnosticDecoderTest {
  private static final URI DOCUMENT = URI.create("file:///site/site.ae");

  private static Map<String, Object> finding(long severity, Map<String, Object> data) {
    var d = new HashMap<String, Object>();
    d.put(
        "range",
        Map.of(
            "start", Map.of("line", 2L, "character", 4L),
            "end", Map.of("line", 2L, "character", 9L)));
    d.put("severity", severity);
    d.put("code", "E1");
    d.put("message", "Something is wrong.");
    d.put("data", data);
    return d;
  }

  private static LanguageServer.Diagnostic decode(Map<String, Object> d) {
    return DiagnosticDecoder.decode("site.ae", null, DOCUMENT, null, null, d);
  }

  @Test
  void diagnosticDataCanCarryAdditionalExplanationFields() {
    var data =
        Map.<String, Object>of(
            "cause",
            "not_accepted",
            "name",
            "platform",
            "summary",
            "A block is misplaced",
            "facts",
            List.of(),
            "details",
            List.of("More"),
            "references",
            List.of(),
            "steps",
            List.of(Map.of("text", "Move the block.")),
            "future",
            "new detail");
    var diagnostic = finding(1, data);
    diagnostic.put("newMember", true);
    var decoded = decode(diagnostic);
    assertEquals("not_accepted", decoded.cause());
    assertEquals("Move the block.", decoded.step());
    assertEquals("Something is wrong.", decoded.message());
  }

  @Test
  void severityThreeIsAcceptedOnlyAsAPendingStanding() {
    assertEquals(3, decode(finding(3, Map.of("standing", "pending"))).severity());
    assertThrows(IllegalArgumentException.class, () -> decode(finding(3, Map.of())));
    assertThrows(
        IllegalArgumentException.class, () -> decode(finding(3, Map.of("standing", "held"))));
    assertThrows(IllegalArgumentException.class, () -> decode(finding(4, Map.of())));
    assertEquals(2, decode(finding(2, Map.of())).severity());
  }

  @Test
  void aRangeOverSeveralLinesKeepsBothEnds() {
    var d = finding(1, Map.of());
    d.put(
        "range",
        Map.of(
            "start", Map.of("line", 2L, "character", 4L),
            "end", Map.of("line", 3L, "character", 1L)));
    var range = decode(d).primaryRange();
    var text = "a\nb\n1234😀\r\nxz";
    assertEquals("😀\r\nx", text.substring(range.offsetIn(text), range.endOffsetIn(text)));
    d.put(
        "range",
        Map.of(
            "start",
            Map.of("line", 2L, "character", 4L),
            "end",
            Map.of("line", 1L, "character", 5L)));
    assertThrows(IllegalArgumentException.class, () -> decode(d));
  }

  @Test
  void labelledLinksKeepTheirOwnSourceAndDoNotDisplaceOtherFindings(@TempDir Path site)
      throws Exception {
    var text = "a\nb\n1234amber";
    var file = site.resolve("first.ae");
    var second = site.resolve("second.ae");
    Files.writeString(file, text);
    Files.writeString(second, "😀amber");
    var first = finding(1, Map.of("primaryLabel", "Repeated name"));
    var range =
        Map.of(
            "start",
            Map.of("line", 0L, "character", 2L),
            "end",
            Map.of("line", 0L, "character", 7L));
    first.put(
        "relatedInformation",
        List.of(
            Map.of(
                "message",
                "Outside",
                "location",
                Map.of("uri", site.resolve("../other.ae").toUri().toString(), "range", range)),
            Map.of(
                "message",
                "Also here",
                "location",
                Map.of("uri", second.toUri().toString(), "range", range)),
            Map.of(
                "message",
                "Bad range",
                "location",
                Map.of("uri", second.toUri().toString(), "range", Map.of()))));
    var result =
        new DiagnosticDecoder(site, null)
            .decode(
                new DocumentLifecycle.Publication(Path.of("first.ae"), null, null, 0),
                file.toUri(),
                List.of(first, finding(2, Map.of())),
                Map.of(Path.of("second.ae"), new DocumentLifecycle.Buffer("😀amber", 1)));
    assertEquals(2, result.size());
    assertEquals("Repeated name", result.getFirst().primaryLabel());
    var links = result.getFirst().related();
    assertEquals(1, links.size());
    assertEquals("Also here", links.getFirst().label());
    assertEquals(Path.of("second.ae"), links.getFirst().file());
    assertEquals(true, links.getFirst().matches("😀amber"));
    assertEquals(false, links.getFirst().matches("😀other"));
    assertEquals(List.of(), result.getLast().related());
  }

  @Test
  void thePreferredFixTitleWinsOverTheFirst() {
    var fixes =
        List.of(
            Map.of("title", "First fix"),
            Map.of("title", "Preferred fix", "preferred", true),
            Map.of("title", "Later fix"));
    assertEquals("Preferred fix", decode(finding(1, Map.of("fixes", fixes))).fixTitle());
    var unpreferred = List.of(Map.of("title", "First fix"), Map.of("title", "Second fix"));
    assertEquals("First fix", decode(finding(1, Map.of("fixes", unpreferred))).fixTitle());
    assertEquals("", decode(finding(1, Map.of())).fixTitle());
  }
}
