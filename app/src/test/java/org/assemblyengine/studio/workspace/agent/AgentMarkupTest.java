package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenu;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicHTML;
import javax.swing.text.BadLocationException;
import javax.swing.text.View;
import org.assemblyengine.studio.agent.AgentProtocol;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Words an agent sends are never read as markup by the option chips, their menus or the line of
/// the turn state, whatever they start with. Swing reads a text that starts with `<html>` as
/// markup, in a label, a button, a menu item and a tooltip alike.
class AgentMarkupTest {
  private static final String HOSTILE = "<html><b>x";

  @BeforeEach
  void install() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  private static Map<String, Object> choice(String value, String name) {
    return Map.of("value", value, "name", name);
  }

  /// An option the agent named, and whose choices it named, with the markup of a hostile agent.
  private static Map<String, Object> option(String id, String category, int choices) {
    var offered = new ArrayList<Map<String, Object>>();
    offered.add(choice("hostile", HOSTILE));
    for (int at = 1; at < choices; at++) offered.add(choice("c" + at, "Choice " + at));
    return Map.of(
        "id",
        id,
        "name",
        HOSTILE,
        "category",
        category,
        "type",
        "select",
        "currentValue",
        "hostile",
        "options",
        offered);
  }

  private static AgentOptions offering(List<Map<String, Object>> offered) {
    var options = new AgentOptions(() -> null, () -> {}, line -> {});
    options.replace(AgentProtocol.configOptions(offered));
    return options;
  }

  /// What a tooltip shows of a component's tip, as Swing makes it: the text of the markup view when
  /// there is one, so a tip that was read as markup shows without its tags.
  private static String shownTip(JComponent owner) throws BadLocationException {
    var tip = owner.createToolTip();
    tip.setTipText(owner.getToolTipText());
    var view = (View) tip.getClientProperty(BasicHTML.propertyKey);
    if (view == null) return tip.getTipText();
    return view.getDocument().getText(0, view.getDocument().getLength()).strip();
  }

  /// Every button and menu item under a menu, submenus included.
  private static List<AbstractButton> items(JPopupMenu menu) {
    var found = new ArrayList<AbstractButton>();
    for (var part : menu.getComponents()) collect(part, found);
    return found;
  }

  private static void collect(Component part, List<AbstractButton> found) {
    if (!(part instanceof AbstractButton button)) return;
    found.add(button);
    if (part instanceof JMenu submenu)
      for (var inner : submenu.getMenuComponents()) collect(inner, found);
  }

  @Test
  void aChipAndItsTooltipShowAnAgentsMarkupAsWritten() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try {
        var chips = new AgentOptionChips(offering(List.of(option("mode", "mode", 2))));
        var chip = chips.chip("mode");
        assertEquals(HOSTILE, chip.getText());
        assertNull(chip.getClientProperty(BasicHTML.propertyKey), "the chip has no markup view");
        assertEquals(HOSTILE + ": " + HOSTILE, shownTip(chip));
      } catch (BadLocationException failure) {
        throw new AssertionError(failure);
      }
    });
  }

  @Test
  void theFoldedMenuShowsAnAgentsMarkupAsWritten() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      // Narrow, with no model option, so every option is behind the fold.
      var chips =
          new AgentOptionChips(
              offering(List.of(option("mode", "mode", 2), option("long", "thought_level", 13))));
      chips.paneWidth(100);
      var all = items(chips.foldedMenu());
      // The submenu of the short option, its two choices, and the item of the long one.
      assertEquals(4, all.size(), all.toString());
      assertEquals(HOSTILE + ": " + HOSTILE, all.get(0).getText());
      assertEquals(HOSTILE, all.get(1).getText());
      assertEquals(HOSTILE + "…", all.get(3).getText());
      for (var item : all)
        assertNull(item.getClientProperty(BasicHTML.propertyKey), item.getText());
    });
  }

  @Test
  void theCommandOfTheTurnStateAndItsTooltipShowAnAgentsMarkupAsWritten() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try {
        var state = new AgentTurnState();
        state.show(AgentTurnState.Phase.RUNNING, "Running", HOSTILE);
        var command = (JLabel) find(state, "agentTurnCommand");
        assertEquals(HOSTILE, command.getText());
        assertNull(command.getClientProperty(BasicHTML.propertyKey));
        assertEquals(HOSTILE, shownTip(command));
      } catch (BadLocationException failure) {
        throw new AssertionError(failure);
      }
    });
  }

  private static Component find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return child;
      if (child instanceof Container nested) {
        var found = find(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }
}
