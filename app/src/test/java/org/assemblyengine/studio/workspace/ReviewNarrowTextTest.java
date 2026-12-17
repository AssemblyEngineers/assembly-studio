package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.util.Map;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// The agent's review at the narrowest the pane goes: each line about the review can be read whole,
/// by wrapping where it does not fit.
class ReviewNarrowTextTest {
  @Test
  void theCheckpointLineCanBeReadWholeAtTheNarrowestWidth() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    var pane = ReviewScreenshotTest.pane();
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
