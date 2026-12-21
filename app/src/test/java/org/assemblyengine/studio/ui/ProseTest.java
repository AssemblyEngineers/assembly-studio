package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class ProseTest {
  @Test
  void showsNoCaretButStaysSelectableFocusableAndAccessible() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var prose = Prose.of("Fetch a world snapshot.", "text-primary");
      assertFalse(prose.isEditable());
      assertTrue(prose.isFocusable());
      prose.getCaret().setVisible(true);
      assertFalse(prose.getCaret().isVisible(), "a paragraph never shows an insertion bar");
      assertTrue(prose.getCaret().isSelectionVisible());
      prose.select(0, 5);
      assertEquals("Fetch", prose.getSelectedText());
      assertEquals("Fetch a world snapshot.", prose.getAccessibleContext().getAccessibleName());
    });
  }

  @Test
  void heightFollowsTheWidthItIsGiven() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var prose = Prose.of("word ".repeat(80), "text-primary");
      prose.setWidthHint(200);
      int narrow = prose.getPreferredSize().height;
      prose.setWidthHint(600);
      int wide = prose.getPreferredSize().height;
      assertTrue(narrow > wide * 2, narrow + " vs " + wide);
    });
  }

  @Test
  void exactTextStartsWhereOrdinaryTextDoes() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var ordinary = Prose.small("sandbox", "text-primary");
      var exact = Prose.mono("minecraft:overworld", "text-primary");
      assertEquals(ordinary.getInsets(), exact.getInsets());
      exact.updateUI();
      assertEquals(ordinary.getInsets(), exact.getInsets(), "after the theme changes");
    });
  }

  @Test
  void aGivenBorderSurvivesAThemeChange() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var prose = Prose.small("Jump to its source.", "text-secondary");
      prose.setBorder(Ui.pad(0, 24, 0, 8));
      prose.updateUI();
      assertEquals(24, prose.getInsets().left);
    });
  }

  /// The lines a text component wraps its text into, from where each character is laid out.
  static List<String> lines(JTextComponent text) throws Exception {
    var lines = new ArrayList<String>();
    var line = new StringBuilder();
    double y = Double.NaN;
    for (int i = 0; i < text.getDocument().getLength(); i++) {
      double at = text.modelToView2D(i).getY();
      if (!Double.isNaN(y) && at != y) {
        lines.add(line.toString());
        line.setLength(0);
      }
      y = at;
      line.append(text.getText(i, 1));
    }
    lines.add(line.toString());
    return lines;
  }

  @Test
  void exactTextWrapsAfterASeparatorAndNeverInsideAWord() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      for (var path :
          List.of(
              "/opt/example/assembly-studio/integration/runtimes/runtime-49eb097c0/ae",
              "data/solved/grade.solved",
              "grade/ground.aeground")) {
        for (int width : List.of(120, 160, 220, 300, 400)) {
          var prose = Prose.mono(path, "text-primary");
          prose.setWidthHint(width);
          prose.setSize(prose.getPreferredSize());
          prose.doLayout();
          try {
            var lines = lines(prose);
            assertEquals(path, String.join("", lines));
            for (int i = 0; i < lines.size() - 1; i++) {
              var line = lines.get(i);
              char last = line.charAt(line.length() - 1);
              assertTrue(
                  " /-_.:,;=".indexOf(last) >= 0,
                  "a line ends inside a word at width " + width + ": " + lines);
            }
          } catch (Exception e) {
            throw new AssertionError(e);
          }
        }
      }
    });
  }

  @Test
  void aWordWiderThanTheLineStillBreaksSoNothingIsClipped() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var prose = Prose.mono("0123456789abcdef0123456789abcdef0123456789abcdef", "text-primary");
      prose.setWidthHint(100);
      prose.setSize(prose.getPreferredSize());
      prose.doLayout();
      try {
        assertTrue(lines(prose).size() > 1);
      } catch (Exception e) {
        throw new AssertionError(e);
      }
    });
  }
}
