package org.assemblyengine.studio.theme;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.event.KeyEvent;
import javax.swing.JComponent;
import javax.swing.JSplitPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

class SplitPaneKeysTest {
  /// A split pane must release its default F8 binding so Next finding works from an embedded field.
  /// Its other divider shortcuts remain available.
  @Test
  void aSplitPaneLeavesF8ToNextFindingAndKeepsItsOtherKeys() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var field = new JTextField("a draft value");
      var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, field, new JTextField());
      var keys = split.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT);
      assertNull(keys.get(KeyStroke.getKeyStroke(KeyEvent.VK_F8, 0)));
      assertNotNull(
          keys.get(KeyStroke.getKeyStroke(KeyEvent.VK_F6, 0)), "F6 still moves between sides");
    });
  }
}
