package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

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
  void aRangeOverSeveralLinesIsRefused() {
    var d = finding(1, Map.of());
    d.put(
        "range",
        Map.of(
            "start", Map.of("line", 2L, "character", 4L),
            "end", Map.of("line", 3L, "character", 1L)));
    assertThrows(IllegalArgumentException.class, () -> decode(d));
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
