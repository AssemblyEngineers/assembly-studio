package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class ListRowsTest {
  /// The title a row shows when it is `width` wide.
  private static String shownTitle(String title, int width) throws Exception {
    var shown = new String[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var list = new JList<String>(new String[] {title});
      list.setSize(width, ListRows.height());
      var renderer =
          ListRows.<String>renderer(
              value -> new ListRows.Cell(value, null, null, false, null, null, false, true));
      var row = (Container) renderer.getListCellRendererComponent(list, title, 0, false, false);
      shown[0] = ((JLabel) row.getComponent(0)).getText();
    });
    return shown[0];
  }

  @Test
  void aTitleThatIsOneLongWordIsCutByCharacterRatherThanHidden() throws Exception {
    var word = "UnreachableNorthernAqueductSupportColumnFoundationFooting";
    var shown = shownTitle(word, 200);
    assertTrue(shown.endsWith("…"), shown);
    assertTrue(shown.length() > 4, "more than the ellipsis shows: " + shown);
    assertTrue(word.startsWith(shown.substring(0, shown.length() - 1)), shown);
  }

  @Test
  void aTitleOfSeveralWordsIsStillCutAtAWord() throws Exception {
    var shown = shownTitle("Column foundation footing is too shallow for the aqueduct span", 220);
    assertTrue(shown.endsWith("…"), shown);
    var kept = shown.substring(0, shown.length() - 1);
    assertTrue(
        "Column foundation footing is too shallow for the aqueduct span".startsWith(kept + " "),
        "ends at a word: " + shown);
    assertEquals(kept.strip(), kept);
  }
}
