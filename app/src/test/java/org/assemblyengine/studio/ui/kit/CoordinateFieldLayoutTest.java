package org.assemblyengine.studio.ui.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Container;
import java.awt.Dimension;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

class CoordinateFieldLayoutTest {
  @Test
  void hidingAnAxisKeepsTheOtherFieldsWhereTheyWere() throws Exception {
    SwingUtilities.invokeAndWait(this::check);
  }

  private void check() {
    StudioTheme.install(Theme.values()[0]);
    var field = new CoordinateField("Point", 1, 2, 3);
    field.setSize(new Dimension(600, 60));
    field.doLayout();
    field.getComponent(0).doLayout();
    var row = (Container) field.getComponent(0);
    row.setSize(600, 40);
    row.doLayout();
    int xBefore = field.axis(0).getX();
    int zBefore = field.axis(2).getX();

    field.setAxisVisible(1, false);
    row.setSize(600, 40);
    row.doLayout();

    assertEquals(xBefore, field.axis(0).getX());
    assertEquals(zBefore, field.axis(2).getX());
  }
}
