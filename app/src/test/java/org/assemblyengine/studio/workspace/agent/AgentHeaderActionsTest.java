package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;

/// The notes in the options menu are actions, so the palette and the Agent menu reach them as the
/// menu does, and a command with no keyboard path is not left in the pane.
class AgentHeaderActionsTest {
  @Test
  void theNotesInTheOptionsMenuRunActionsAndTheRegistryHasThem() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var ran = new ArrayList<String>();
      var header = new AgentHeader("Site", failure -> {}, () -> {}, id -> null, ran::add, on -> {});
      var items = new ArrayList<JMenuItem>();
      for (var part : header.optionsMenu().getComponents())
        if (part instanceof JMenuItem item) items.add(item);
      for (var label : List.of("About agent turns", "What Studio sends"))
        items.stream()
            .filter(item -> label.equals(item.getText()))
            .findFirst()
            .orElseThrow()
            .doClick();
      assertEquals(List.of("agent.about-turns", "agent.show-sent"), ran);
      for (var id : ran)
        assertEquals(
            1, Actions.all().stream().filter(action -> action.id().equals(id)).count(), id);
    });
  }
}
