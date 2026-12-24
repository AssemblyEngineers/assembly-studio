package org.assemblyengine.studio.workspace.review;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class HeldKitsTest {
  private static final LeftAlone WALL = new LeftAlone("data/kits/wall.aekit", "it is a link");
  private static final LeftAlone ROOF = new LeftAlone("data/kits/roof.aekit", "it is missing");

  @BeforeAll
  static void install() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  /// A button that says whether it has the focus and counts the times it asks for it, since no
  /// component has the focus without a window.
  private static final class Watched extends JButton {
    private boolean focused;
    private int asked;

    @Override
    public boolean isFocusOwner() {
      return focused;
    }

    @Override
    public boolean requestFocusInWindow() {
      asked++;
      return true;
    }
  }

  @Test
  void aFocusedButtonAsksForTheFocusBackWhenTheListChanges() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var button = new Watched();
      var held = new HeldKits(button);
      held.show(List.of(WALL), "Undo changes", "Undo Keep changes", 0);
      button.focused = true;

      held.show(List.of(WALL), "Undo changes", "Undo Keep changes", 0);
      assertEquals(0, button.asked, "nothing was rebuilt");

      held.show(List.of(WALL, ROOF), "Undo changes", "Undo Keep changes", 0);
      assertEquals(1, button.asked);

      button.focused = false;
      held.show(List.of(ROOF), "Undo changes", "Undo Keep changes", 0);
      assertEquals(1, button.asked, "the focus was elsewhere");

      button.focused = true;
      held.show(List.of(), "Undo changes", "Undo Keep changes", 0);
      assertEquals(1, button.asked, "nothing is held, so the button is gone");
    });
  }
}
