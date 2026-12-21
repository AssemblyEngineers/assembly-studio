package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Dimension;
import javax.swing.BoxLayout;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ScrollPaneConstants;
import org.assemblyengine.studio.theme.StudioTheme;
import org.junit.jupiter.api.Test;

class PaletteEdgeTest {
  private static final int ROW = 40;

  @Test
  void aShortCanvasCutsThePaletteBelowAWholeRowAndAFade() {
    var tools = palette(6);
    int chrome = tools.getPreferredSize().height - 6 * ROW;
    int fade = StudioTheme.px("space-24");

    int height = PaletteEdge.rowHeight(tools, 150);
    assertTrue(height <= 150, "the palette stays inside the room it has");
    assertEquals(0, (height - chrome - fade) % ROW, "the fade starts at the end of a whole row");
    assertTrue(height - chrome - fade >= ROW, "at least one row shows whole");

    tools.setSize(tools.getPreferredSize().width, height);
    tools.doLayout();
    assertTrue(PaletteEdge.cut(tools));
    assertTrue(PaletteEdge.moreBelow(tools));
  }

  @Test
  void aPaletteThatFitsKeepsItsRoomAndNoFade() {
    var tools = palette(3);
    assertEquals(500, PaletteEdge.rowHeight(tools, 500));
    tools.setSize(tools.getPreferredSize());
    assertFalse(PaletteEdge.cut(tools));
    assertFalse(PaletteEdge.moreBelow(tools));
  }

  private static JScrollPane palette(int rows) {
    var rail = new JPanel();
    rail.setLayout(new BoxLayout(rail, BoxLayout.Y_AXIS));
    for (int i = 0; i < rows; i++) {
      var row = new JPanel();
      var size = new Dimension(100, ROW);
      row.setPreferredSize(size);
      row.setMinimumSize(size);
      row.setMaximumSize(size);
      rail.add(row);
    }
    return new JScrollPane(
        rail,
        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
  }
}
