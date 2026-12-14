package org.assemblyengine.studio.theme;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.List;
import javax.accessibility.AccessibleRole;
import javax.swing.JScrollBar;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/// A scroll bar's arrow buttons are buttons to a screen reader, so each has a name.
class StudioScrollBarUITest {
  @Test
  void everyScrollBarOfEveryThemeNamesItsArrowButtons() throws Exception {
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var pane = new JScrollPane(new JTextArea(40, 40));
        var names = new ArrayList<String>();
        for (var bar :
            new JScrollBar[] {pane.getVerticalScrollBar(), pane.getHorizontalScrollBar()}) {
          assertInstanceOf(StudioScrollBarUI.class, bar.getUI(), theme.id());
          var context = bar.getAccessibleContext();
          for (int i = 0; i < context.getAccessibleChildrenCount(); i++) {
            var child = context.getAccessibleChild(i).getAccessibleContext();
            if (child.getAccessibleRole() == AccessibleRole.PUSH_BUTTON)
              names.add(child.getAccessibleName());
          }
        }
        assertEquals(
            List.of("Scroll down", "Scroll left", "Scroll right", "Scroll up"),
            names.stream().sorted().toList(),
            theme.id());
      });
    }
  }

  @Test
  void detachedPopupsAndReattachedCardsFollowEveryThemeTransition() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      for (var from : Theme.values()) {
        for (var to : Theme.values()) {
          if (from == to) continue;
          StudioTheme.install(from);
          var menu = new javax.swing.JPopupMenu();
          var mode = new javax.swing.JRadioButtonMenuItem("3D");
          var top = new javax.swing.JRadioButtonMenuItem("Top");
          var side = new javax.swing.JRadioButtonMenuItem("Side");
          var render = new javax.swing.JRadioButtonMenuItem("Render");
          var nested = new javax.swing.JMenu("More");
          var nestedItem = new javax.swing.JMenuItem("Render");
          nested.add(nestedItem);
          var tokenLabel = StudioTheme.fg(new javax.swing.JLabel("Hint"), "text-secondary");
          var tip = new javax.swing.JToolTip();
          tip.setTipText("A cached tip");
          var card = new javax.swing.JPanel();
          card.add(tokenLabel);
          var host = new javax.swing.JPanel();
          host.addNotify();
          try {
            StudioTheme.switchTo(to);
            // Preview assembles its cached mode items only when opening the menu.
            menu.add(mode);
            menu.add(top);
            menu.add(side);
            menu.add(render);
            menu.add(nested);
            var popup = javax.swing.PopupFactory.getSharedInstance().getPopup(null, menu, 0, 0);
            assertEquals(StudioTheme.color("surface-raised"), menu.getBackground());
            assertEquals(StudioTheme.color("text-primary"), mode.getForeground());
            assertEquals(StudioTheme.color("text-primary"), top.getForeground());
            assertEquals(StudioTheme.color("text-primary"), side.getForeground());
            assertEquals(StudioTheme.color("text-primary"), render.getForeground());
            popup.hide();
            var submenu =
                javax.swing.PopupFactory.getSharedInstance()
                    .getPopup(null, nested.getPopupMenu(), 0, 0);
            assertEquals(StudioTheme.color("text-primary"), nestedItem.getForeground());
            submenu.hide();
            var tooltip = javax.swing.PopupFactory.getSharedInstance().getPopup(null, tip, 0, 0);
            assertEquals(StudioTheme.color("text-primary"), tip.getForeground());
            tooltip.hide();
            host.add(card);
            assertEquals(StudioTheme.color("surface-panel"), card.getBackground());
            assertEquals(StudioTheme.color("text-secondary"), tokenLabel.getForeground());
          } finally {
            host.removeNotify();
          }
        }
      }
    });
  }
}
