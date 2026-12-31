package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// What a solve, an overlap or a terrace changes about the levels a pad can reach.
class EarthworksPadReachLiveTest extends EarthworksPadReachSupport {
  /// Pad 2 reports that its level is unchecked until an accepted solve surveys Area 2. After
  /// acceptance the edge permits only the ground's level, and the unchecked note clears.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void acceptingASolveChecksAPadOnTheEdgeOfASmallArea(Theme theme) throws Exception {
    var live = open(theme, SECOND_AREA_AND_PAD);
    var view = live.view();
    try {
      awaitUnchecked(
          live, PAD_TWO_LEVEL, "Pad 2 needs a ground survey in Area 2. Solve to check its level.");
      solveAndAccept(view);
      await(
          () ->
              edt(() ->
                  earthworks(view)
                      .levelRange(PAD_TWO_LEVEL, Optional.empty())
                      .equals(Optional.of(new Contributions.LevelRange(-61, -61)))),
          () ->
              "Pad 2 was not checked against the accepted survey: "
                  + edt(() -> earthworks(view).levelRange(PAD_TWO_LEVEL, Optional.empty())));
      await(
          () ->
              edt(() ->
                  !levelNote(view, "unchecked-pads-1-level")
                      && !levelNote(view, "no-level-pads-1-level")),
          () ->
              "A note stayed after the accepted solve checked the level: "
                  + edt(() -> text(view.elementInspector())));
      assertEquals(
          "Level -60 can’t be reached. Reachable levels: -61 only.",
          typeRefusedLevel(live, PAD_TWO_LEVEL, new Contributions.LevelRange(-61, -61), "-60"));
      ReviewScreenshotTest.shoot("edge-pad-checked-after-accept", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void acceptingASolveShowsTheOverlappingPadsReach(Theme theme) throws Exception {
    var live =
        open(
            theme,
            text ->
                text.replace(
                        "} }\n  ]\n  pads",
                        "} },\n"
                            + "    { box = { min = [0, -32, 1] max = [3, -20, 5] } },\n"
                            + "    { box = { min = [5, -32, 5] max = [8, -20, 9] } }\n"
                            + "  ]\n  pads")
                    .replace(
                        "level = -60 }\n  ]",
                        "level = -60 },\n"
                            + "    { box = { min = [1, -32, 2] max = [2, -20, 3] } level = -61 }\n"
                            + "  ]"));
    var level = new Jobs.Subject("bay.grade", "pads", OptionalInt.of(0), Optional.of("level"));
    var view = live.view();
    try {
      awaitUnchecked(
          live,
          level,
          "Checking Pad 1's level across Area 1 and Area 3 needs a survey in Area 2. Solve to check it.");
      solveAndAccept(view);
      await(
          () ->
              edt(() -> {
                var reach = earthworks(view).levelRange(level, Optional.empty()).orElse(null);
                if (reach instanceof Contributions.LevelRange range) {
                  var field = numberField(named(view.elementInspector(), "field-pads-0-level"));
                  return field != null
                      && field.rangeText().equals(range.lowest() + " to " + range.highest())
                      && named(view.elementInspector(), "reachable-pads-0-level") == null
                      && range.lowest() <= -60
                      && range.highest() >= -60;
                }
                return false;
              }),
          () ->
              "The accepted pad reach was not shown: " + edt(() -> text(view.elementInspector())));
      ReviewScreenshotTest.shoot("overlapping-pad-reach", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void anActiveTerraceBesideThePadNamesWhyTheCheckNeedsSolve(Theme theme) throws Exception {
    var live = open(theme, text -> activeTerrace(text, 5));
    try {
      solveAndAccept(live.view());
      awaitUnchecked(
          live,
          new Jobs.Subject("bay.grade", "pads", OptionalInt.of(0), Optional.of("level")),
          "Terrace 1 can change the slopes around Pad 1. Solve to check its level.");
      ReviewScreenshotTest.shoot("pad-near-terrace-slope", theme, live.view(), WINDOW);
    } finally {
      live.close();
    }
  }

  @Test
  void stoppedSolveAndAddedAreaReplaceEarlierAcceptance() throws Exception {
    var live =
        open(
            Theme.DARK,
            text ->
                text.replace("min = [6, -64, 6]", "min = [4, -64, 6]")
                    .replace("level = -60", "level = -61"));
    var view = live.view();
    try {
      solveAndAccept(view);
      var source = live.source();
      SwingUtilities.invokeAndWait(() -> {
        String before = source.getText();
        // The centered pad above the ground requires a write below the new floor.
        String after =
            before
                .replace("min = [4, -64, 6]", "min = [6, -64, 6]")
                .replace("level = -61", "level = -60")
                .replace("min = [4, -64, 4]", "min = [4, -61, 4]");
        assertNotEquals(before, after);
        source.setText(after);
      });
      await(
          () -> edt(() -> !statusText(view).contains("Solve accepted.")),
          () -> "The earlier acceptance survived the edit: " + state(view));
      runWhenAvailable(view, SOLVE);
      SolvePreviewSteps.start(view);
      await(
          () ->
              edt(() ->
                  "Solve stopped"
                      .equals(text(named(view.elementInspector(), "earthworks-solve-state")))),
          () -> "The floor solve did not stop: " + state(view));
      SwingUtilities.invokeAndWait(() -> {
        String before = source.getText();
        String after =
            before.replace(
                "} }\n  ]\n  pads",
                "} },\n    { box = { min = [11, -64, 11] max = [12, -56, 12] } }\n  ]\n  pads");
        assertNotEquals(before, after);
        source.setText(after);
        assertFalse(statusText(view).contains("Solve accepted."));
        assertFalse(view.statusBar().hasAction(ReviewTestHooks.UNDO_ACCEPT));
      });
    } finally {
      live.close();
    }
  }

  /// A pad that cannot be at both heights its columns are held at says so at its level, naming the
  /// pad and what holds it, instead of saying it was not checked.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aPadHeldAtTwoHeightsSaysNoLevelIsReachable(Theme theme) throws Exception {
    var live = open(theme, PAD_HELD_AT_TWO_HEIGHTS);
    var view = live.view();
    String reason = "Pad 2 can't meet both Pad 1 and Area 1's edge.";
    try {
      await(
          () -> edt(() -> levelNote(view, "no-level-pads-1-level")),
          () ->
              "Pad 2's level did not say no level is reachable: "
                  + edt(() -> text(view.elementInspector())));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            Optional.of(new Contributions.NoLevel(reason)),
            earthworks(view).levelRange(PAD_TWO_LEVEL, Optional.empty()));
        var note = (JTextComponent) named(view.elementInspector(), "no-level-pads-1-level");
        assertEquals("No level is reachable here: " + reason, note.getText());
        assertFalse(levelNote(view, "unchecked-pads-1-level"));
      });
      assertEquals(
          "Level -61 can’t be reached. No level is reachable here: " + reason,
          typeRefusedLevel(live, PAD_TWO_LEVEL, new Contributions.NoLevel(reason), "-61"));
      ReviewScreenshotTest.shoot("pad-no-level-reachable", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }

  /// Review reports three newly targeted cells even though the grading totals stay the same.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void reviewSaysHowManyCellsMovedWhenTheCountsMatch(Theme theme) throws Exception {
    var live = open(theme, PAD_ONE_MOVED_EAST);
    var view = live.view();
    try {
      runWhenAvailable(view, SOLVE);
      SolvePreviewSteps.start(view);
      await(
          () -> edt(() -> view.proposals().isOpen() && !proposals(view.proposals()).busy()),
          () -> "The solve did not open Review: " + state(view));
      SwingUtilities.invokeAndWait(() -> {
        for (int pass = 0; pass < 4; pass++) layout(view);
      });
      var shown =
          edt(() ->
              text(named(proposals(view.proposals()).pane().component(), "solvePreviewSummary")));
      // The site's pinned Earthworks module supplies the lead, including on older sites.
      var expected =
          List.of(
              "Cut or fill at 3 new cells · Cut 0 · Fill 20",
              "Same counts, different cells: 3 cells moved · Cut 0 · Fill 20");
      assertTrue(expected.contains(shown), () -> "Expected one of " + expected + ", got " + shown);
      ReviewScreenshotTest.shoot("review-cells-moved", theme, view, WINDOW);
    } finally {
      live.close();
    }
  }
}
