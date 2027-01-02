package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.stream.Stream;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.serve.StopPlace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class DiagnosticLocationTest {
  @org.junit.jupiter.api.Test
  void rejectsMalformedEngineLocations() {
    var bad =
        java.util.List.of(
            new org.assemblyengine.studio.findings.Findings.SourceLocation(Path.of("file"), 0, 1),
            new org.assemblyengine.studio.findings.Findings.SourceLocation(Path.of("file"), 1, 0),
            new org.assemblyengine.studio.findings.Findings.SourceLocation(
                Path.of("../file"), 1, 1),
            new org.assemblyengine.studio.findings.Findings.SourceLocation(Path.of("/file"), 1, 1),
            new org.assemblyengine.studio.findings.Findings.SourceLocation(Path.of("C:foo"), 1, 1),
            new org.assemblyengine.studio.findings.Findings.SourceLocation(Path.of("a\\b"), 1, 1));
    for (var location : bad) assertTrue(DiagnosticLocation.from(location).isEmpty());
    assertTrue(
        DiagnosticLocation.from(
                new org.assemblyengine.studio.findings.Findings.SourceLocation(null, 1, 1))
            .isEmpty());
    assertTrue(
        DiagnosticLocation.from(
                new org.assemblyengine.studio.findings.Findings.SourceLocation(
                    Path.of("file"), 1, 1))
            .isPresent());
  }

  @ParameterizedTest
  @MethodSource("invalidDiagnostics")
  void invalidCoordinatesAndPathsHaveNoEditorLocation(Diagnostic diagnostic) {
    assertTrue(DiagnosticLocation.from(diagnostic).isEmpty());
  }

  static Stream<Diagnostic> invalidDiagnostics() {
    return Stream.of(
        diagnostic("site.ae", -1, 0, 0),
        diagnostic("site.ae", 0, -1, 0),
        diagnostic("site.ae", 0, 4, 3),
        diagnostic("site.ae", Integer.MAX_VALUE, 0, 0),
        diagnostic("site.ae", 0, Integer.MAX_VALUE, Integer.MAX_VALUE),
        diagnostic("bad\u0000path.ae", 0, 0, 0),
        null);
  }

  @org.junit.jupiter.api.Test
  void validLocationPreservesPathAndConvertsZeroBasedCoordinates() {
    var location = DiagnosticLocation.from(diagnostic("../plots/east.ae", 9, 5, 18)).orElseThrow();

    assertEquals(Path.of("../plots/east.ae"), location.file());
    assertEquals(10, location.line());
    assertEquals(6, location.column());
  }

  @org.junit.jupiter.api.Test
  void validatesWholeRangeInUtf16IncludingLineEnds() {
    String text = "ab\r\n😀x\n";
    assertTrue(DiagnosticLocation.from(diagnostic("x", 0, 2, 2)).orElseThrow().fits(text));
    assertTrue(DiagnosticLocation.from(diagnostic("x", 1, 2, 3)).orElseThrow().fits(text));
    assertTrue(DiagnosticLocation.from(diagnostic("x", 2, 0, 0)).orElseThrow().fits(text));
    assertFalse(DiagnosticLocation.from(diagnostic("x", 0, 2, 3)).orElseThrow().fits(text));
    assertFalse(DiagnosticLocation.from(diagnostic("x", 1, 4, 4)).orElseThrow().fits(text));
    assertFalse(DiagnosticLocation.from(diagnostic("x", 3, 0, 0)).orElseThrow().fits(text));
  }

  @org.junit.jupiter.api.Test
  void emptyFileAcceptsOnlyZeroRange() {
    assertTrue(DiagnosticLocation.from(diagnostic("x", 0, 0, 0)).orElseThrow().fits(""));
    assertFalse(DiagnosticLocation.from(diagnostic("x", 0, 0, 1)).orElseThrow().fits(""));
    assertFalse(DiagnosticLocation.from(diagnostic("x", 0, 1, 1)).orElseThrow().fits(""));
  }

  @Test
  void aClosedLinkCannotSelectTextFromAChangedFile() {
    var link =
        new FindingPlace(
            Path.of("piece.ae"), new Diagnostic.SourceRange(3, 7, 12), "Also here", null);
    var point = DiagnosticLocation.from(link);
    assertTrue(point.approximate());
    assertFalse(link.matches("new"));
    assertEquals(point, point.resolveIn("new"));
  }

  @Test
  void aStopJumpMustStillMatchTheJobCaptureWhenTheEditorOpens() {
    var text = "😀a\r\nbc";
    var hash = "de8d074e573c85737cd4ea95566d48d81f84b1ae83f4d90dbcce035dee53b7e0";
    var place =
        new StopPlace(
            Path.of("piece.ae"), new StopPlace.Point(1, 2), new StopPlace.Point(2, 2), hash);
    var jump = DiagnosticLocation.from(place);
    assertNull(jump.resolveIn(text.replace("a", "z")));
    var checked = jump.resolveIn(text);
    assertEquals(1, checked.line());
    assertEquals(3, checked.column());
    assertEquals(2, checked.endLine());
    assertEquals(1, checked.end());
  }

  private static Diagnostic diagnostic(String file, int line, int start, int end) {
    return new Diagnostic(file, line, start, end, 1, "AE1000", "", "", "");
  }
}
