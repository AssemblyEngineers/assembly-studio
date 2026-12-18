package org.assemblyengine.studio.workspace.drawing;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Target;
import org.assemblyengine.studio.serve.ToolClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.api.Test;

/// The exact point dialogs: running the command again submits, switching dialogs dismisses the
/// other one, and the corner form moves both corners.
class PointEntryDialogTest {
  @Test
  void pointDialogsSubmitOnTheSecondRunAndGiveWayToEachOther() throws Exception {
    var channel = recordedTools();
    var tool = new ToolClient(channel).list().join().getFirst();
    try (var ui = onEdt(() -> new ToolPanelHarness(channel))) {
      awaitState(() -> !ui.panel.loading(), "recorded tool catalog");
      SwingUtilities.invokeAndWait(() -> {
        var panel = ui.panel;
        panel.session().begin(tool, Target.of("piece.ae", new WorkspaceEdit.Position(0, 0)));
        var shown = new ArrayList<DialogScaffold>();
        var dismissed = new ArrayList<DialogScaffold>();
        panel.presentDialogs((scaffold, title, modal) -> {
          shown.add(scaffold);
          scaffold.onDismiss(() -> dismissed.add(scaffold));
        });

        panel.run("tools.coordinates");
        assertEquals(1, shown.size());
        var move = shown.getLast();
        assertEquals("Move point", panel.drawingActionName("tools.coordinates"));
        fields(move).getFirst().setText("3, 4, 4");
        panel.run("tools.coordinates");
        assertEquals(1, shown.size(), "the second run submits instead of opening again");
        assertEquals(new Point(3000, 4000, 4000), panel.session().handles().getFirst().position());
        assertFalse(dismissed.contains(move));

        panel.run("tools.insert");
        assertTrue(dismissed.contains(move), "the add dialog replaces the move dialog");
        assertEquals("Add point", panel.drawingActionName("tools.insert"));
        assertNull(panel.drawingActionName("tools.coordinates"));
        shown.getLast().dismiss();

        var corners = new AtomicBoolean();
        panel.presentDialogs((scaffold, title, modal) -> {
          var both = fields(scaffold);
          both.getFirst().setText("2, 4, 4");
          both.getLast().setText("6, 4, 7");
          scaffold.onDismiss(() -> corners.set(true));
          scaffold.primaryButton().doClick(0);
        });
        panel.run("tools.box");
        assertTrue(corners.get(), "a valid corner form closes");
        assertEquals(
            List.of(new Point(2000, 4000, 4000), new Point(6000, 4000, 7000)),
            panel.session().handles().stream().map(ToolClient.HandlePoint::position).toList());
      });
    }
  }

  private static List<JTextField> fields(Container parent) {
    var result = new ArrayList<JTextField>();
    for (Component child : parent.getComponents()) {
      if (child instanceof JTextField field) result.add(field);
      if (child instanceof Container container) result.addAll(fields(container));
    }
    return result;
  }

  private static RecordedServe recordedTools() {
    return new RecordedServe(
        Path.of(System.getProperty("studio.root", ".."))
            .resolve("fixtures/test-extension/recordings"));
  }
}
