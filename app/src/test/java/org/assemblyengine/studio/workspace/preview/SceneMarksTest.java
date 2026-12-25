package org.assemblyengine.studio.workspace.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.findings.Findings;
import org.junit.jupiter.api.Test;

class SceneMarksTest {
  @Test
  void aClickedMarkerSaysWhereItIsAndHowManyCellsItsFindingLeftOut() {
    assertEquals("Finding at X 1, Y 65, Z -40.", SceneMarks.describe(finding(0)));
    assertEquals(
        "Finding at X 1, Y 65, Z -40. 24 more cells are not listed.",
        SceneMarks.describe(finding(24)));
  }

  private static Findings.Finding finding(long omitted) {
    var finding =
        EngineFinding.parse(
            Map.of(
                "code",
                "AE6019",
                "cause",
                "changed",
                "message",
                "Left.",
                "cells",
                List.of(List.of(1L, 65L, -40L)),
                "cells_omitted",
                omitted));
    return Findings.fromEngine(List.of(finding)).getFirst();
  }
}
