package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.Map;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.junit.jupiter.api.Test;

/// The agent's review at the narrowest the pane goes: each line about the review can be read whole,
/// by wrapping where it does not fit.
class AgentReviewReadingTest {
  @Test
  void theCheckpointLineCanBeReadWholeAtTheNarrowestWidth() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    var pane = ReviewPaneScreenshotTest.pane();
    var review = ReviewPaneTest.demoReview();
    SwingUtilities.invokeAndWait(() -> pane.showAgent(review, 2, Map.of(), "", null, false, false));
    SwingUtilities.invokeAndWait(() -> {
      ReviewScreenshotTest.capture(pane, new Dimension(300, 760), () -> {});
      var line = withText(pane, "Checkpoint saved ");
      assertNotNull(line, "the review says when its checkpoint was saved");
      assertTrue(
          line.getText().endsWith("2 local design files"), "the line is whole: " + line.getText());
      assertTrue(readable(line), "the line is cut off at 300: " + line.component().getBounds());
    });
  }

  @Test
  void whatACommentIsAboutCanBeReadWholeForALongFileName() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.LIGHT));
    var pane = ReviewPaneScreenshotTest.pane();
    var demo = ReviewPaneTest.demoReview();
    var files = new ArrayList<>(demo.files());
    var first = files.getFirst();
    var path = "plots/eastern_approach/platform_deck_extension_north_side_with_signals.ae";
    files.set(
        0,
        new Review.FileDiff(
            path, first.kind(), first.data(), first.text(), first.before(), first.after()));
    var review =
        new Review(
            demo.checkpoint(),
            demo.created(),
            files,
            demo.design(),
            demo.designNote(),
            demo.before(),
            demo.after(),
            demo.annotations());
    SwingUtilities.invokeAndWait(() -> pane.showAgent(review, 2, Map.of(), "", null, false, false));
    for (int width : new int[] {300, 480}) {
      SwingUtilities.invokeAndWait(() -> {
        ReviewScreenshotTest.capture(pane, new Dimension(width, 820), () -> {});
        var line = withText(pane, "About ");
        assertNotNull(line, "the comment box says what it is about");
        assertEquals("About " + path, line.getText());
        assertTrue(readable(line), "the line is cut off at " + width);
      });
    }
  }

  @Test
  void aBlockedKeepSaysWhyInThePane() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    var why = "Save or close plots/east.ae before you keep the changes.";
    var pane = ReviewPaneScreenshotTest.pane(why);
    var review = ReviewPaneTest.demoReview();
    SwingUtilities.invokeAndWait(() -> {
      pane.showAgent(review, 2, Map.of(), "", null, false, false);
      ReviewScreenshotTest.capture(pane, new Dimension(300, 760), () -> {});
      assertNull(withText(pane, why), "a reason that may last only a moment flashes");
    });
    SwingTestSignals.awaitState(
        () -> {
          ReviewScreenshotTest.capture(pane, new Dimension(300, 760), () -> {});
          return withText(pane, why) != null;
        },
        "the reason beside the blocked Keep",
        5);
    SwingUtilities.invokeAndWait(() -> {
      ReviewScreenshotTest.capture(pane, new Dimension(300, 760), () -> {});
      assertTrue(readable(withText(pane, why)), "the reason is cut off at 300");
    });
    ReviewScreenshotTest.shootEveryTheme("review-agent-blocked-300", pane, new Dimension(300, 760));
  }

  @Test
  void theCountOfChangedElementsCanBeReadWholeAtTheNarrowestWidth() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.LIGHT));
    var pane = ReviewPaneScreenshotTest.pane();
    var review = ReviewPaneTest.demoReview();
    SwingUtilities.invokeAndWait(() -> {
      pane.showReview(review, ReviewPane.Source.CHECKPOINT);
      pane.tabs().setSelectedIndex(0);
      ReviewScreenshotTest.capture(pane, new Dimension(300, 560), () -> {});
      var line = withText(pane, "4 elements changed");
      assertNotNull(line, "the review counts the changed elements");
      assertTrue(readable(line), "the count is cut off at 300: " + line.getText());
    });
    ReviewScreenshotTest.shootEveryTheme("review-checkpoint-300", pane, new Dimension(300, 560));
  }

  private interface Text {
    String getText();

    Component component();
  }

  private static Text withText(Container root, String start) {
    for (var child : root.getComponents()) {
      if (!child.isVisible()) continue;
      String text =
          child instanceof JLabel label
              ? label.getText()
              : child instanceof JTextComponent area ? area.getText() : null;
      if (text != null && text.startsWith(start))
        return new Text() {
          public String getText() {
            return text;
          }

          public Component component() {
            return child;
          }
        };
      if (child instanceof Container inner) {
        var found = withText(inner, start);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static boolean readable(Text text) {
    var component = text.component();
    var wanted = component.getPreferredSize();
    if (component instanceof JLabel) return component.getWidth() >= wanted.width;
    return component.getHeight() >= wanted.height && component.getWidth() > 0;
  }
}
