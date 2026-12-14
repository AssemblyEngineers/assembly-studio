package org.assemblyengine.studio.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class DrawingPromptThemeTest {
  /// A theme change used to give the prompt's lines the text area's default margin, so the prompt
  /// grew and moved under the pointer of a builder who changed theme while drawing.
  @Test
  void aThemeChangeLeavesThePromptsLinesUnpadded() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var prompt = new DrawingPrompt();
      var before = insets(prompt);
      assertFalse(before.isEmpty());
      for (var theme : List.of(Theme.LIGHT, Theme.HIGH_CONTRAST, Theme.DARK)) {
        StudioTheme.switchTo(theme);
        StudioTheme.refreshTree(prompt);
        assertEquals(before, insets(prompt), theme.id());
      }
    });
  }

  private static List<String> insets(Component component) {
    var found = new ArrayList<String>();
    if (component instanceof JTextArea area) found.add(area.getInsets().toString());
    if (component instanceof Container container)
      for (var child : container.getComponents()) found.addAll(insets(child));
    return found;
  }
}
