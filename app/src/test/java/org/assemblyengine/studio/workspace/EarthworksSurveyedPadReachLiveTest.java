package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.shapes.LevelValidation;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// The Inspector refuses the levels that the solver refuses after a survey.
class EarthworksSurveyedPadReachLiveTest extends EarthworksPadReachSupport {
  @ParameterizedTest
  @MethodSource("surveyedRanges")
  void anAcceptedSurveyRefusesTheSameOutOfRangeLevelAsTheRealSolver(Theme theme, ReachCase test)
      throws Exception {
    var ground =
        switch (test.name()) {
          case "pad-held-by-shore" -> GroundFixture.SHORE;
          case "pad-with-landform" -> GroundFixture.SHALLOW_SOIL;
          default -> GroundFixture.PLAIN;
        };
    var live = open(theme, test.design(), ground);
    try {
      var level =
          new Jobs.Subject("bay.grade", "pads", OptionalInt.of(test.row()), Optional.of("level"));
      if (test.name().equals("pad-spanning-two-areas"))
        awaitUnchecked(
            live,
            level,
            "Checking Pad 2's level across Area 1 and Area 2 needs a survey in Area 2. Solve to check it.");
      if (test.name().equals("pad-with-landform"))
        awaitUnchecked(live, level, "Pad 1 needs a ground survey. Solve grade to check its level.");
      solveAndAccept(live.view());
      var range = new Contributions.LevelRange(test.low(), test.high());
      var frame = new AtomicReference<BufferedImage>();
      assertEquals(
          "Level " + test.refused() + " can’t be reached. " + LevelValidation.text(range) + ".",
          typeRefusedLevel(
              live,
              level,
              range,
              Integer.toString(test.refused()),
              () ->
                  frame.set(
                      ReviewScreenshotTest.capture(
                          live.view(), WINDOW, () -> assertRefusalInView(live, test, level)))));
      ReviewScreenshotTest.writeCapture("level-refusal-" + test.name(), theme, frame.get());
    } finally {
      live.close();
    }
    assertSolverStops(live, test.refused(), test.stop());
  }

  private static void assertRefusalInView(Live live, ReachCase test, Jobs.Subject level) {
    var inspector = live.view().elementInspector();
    var refusal = (JTextComponent) named(inspector, "refusal-pads-" + test.row() + "-level");
    assertEquals("inspector", live.view().dockHost().selectedTaskPane());
    var bounds = new Rectangle(refusal.getSize());
    refusal.scrollRectToVisible(bounds);
    assertTrue(
        !bounds.isEmpty() && refusal.getVisibleRect().contains(bounds),
        () ->
            "The visible Inspector must include the complete reason: size "
                + bounds
                + ", visible "
                + refusal.getVisibleRect()
                + ", laid out "
                + inspector.isValid()
                + ", showing "
                + refusal.isShowing()
                + ", refusal \""
                + refusal.getText()
                + "\", field "
                + (named(inspector, "field-pads-" + test.row() + "-level")
                        instanceof JTextField field
                    ? field.getText()
                        + " enabled "
                        + field.isEnabled()
                        + " focused "
                        + (live.window().getFocusOwner() == field)
                        + " range "
                        + numberField(field).rangeText()
                    : "none")
                + ", reach "
                + earthworks(live.view()).levelRange(level, Optional.empty())
                + ", inspector "
                + text(inspector));
    var middle =
        SwingUtilities.convertPoint(refusal, bounds.width / 2, bounds.height / 2, live.view());
    var hit = SwingUtilities.getDeepestComponentAt(live.view(), middle.x, middle.y);
    assertTrue(
        hit == refusal || SwingUtilities.isDescendingFrom(hit, refusal),
        "The level refusal is visible and uncovered");
  }
}
