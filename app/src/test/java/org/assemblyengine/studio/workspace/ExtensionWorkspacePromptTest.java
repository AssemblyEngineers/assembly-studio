package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;

final class ExtensionWorkspacePromptTest {
  @Test
  void pickerUsesOnlyItsLeadAndFallsBackWhenBlank() {
    assertEquals(
        "Pick a landform.",
        ExtensionWorkspace.pickPromptLead("Pick a landform. Use the arrow keys, then Enter."));
    assertEquals("Pick an element.", ExtensionWorkspace.pickPromptLead("  "));
  }

  @Test
  void theLoadQuestionRepliesAsEachChoiceIsMade() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      assertEquals(List.of(true), choose(load -> load.primaryButton().doClick()));
      assertEquals(List.of(false), choose(load -> load.closeButton().doClick()));
      assertEquals(List.of(false), choose(ExtensionWorkspacePromptTest::pressEscape));
    });
  }

  // What a dialog replied while the choice was being made, before anything could have returned.
  private static List<Boolean> choose(Consumer<DialogScaffold> choice) {
    var replies = new ArrayList<Boolean>();
    var dialog = ExtensionWorkspace.loadConfirmation("Earthworks", "a".repeat(64));
    BooleanSupplier load = ExtensionWorkspace.replyOnChoice(dialog, replies::add);
    assertFalse(load.getAsBoolean());
    choice.accept(dialog);
    assertTrue(replies.equals(List.of(load.getAsBoolean())), replies::toString);
    return replies;
  }

  private static void pressEscape(DialogScaffold dialog) {
    Object name =
        dialog.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(KeyStroke.getKeyStroke("ESCAPE"));
    dialog
        .getActionMap()
        .get(name)
        .actionPerformed(new ActionEvent(dialog, ActionEvent.ACTION_PERFORMED, "Escape"));
  }
}
