package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.StudioDeskTest.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JFrame;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.serve.RollbackComparison.At;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Operation;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.Phase;
import org.assemblyengine.studio.workspace.worldchange.OperationFollowThrough.State;
import org.assemblyengine.studio.workspace.worldchange.WorldChangeTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OperationResultsTest {
  private static final String PLAN = "p-49bcd844612d72ac";
  private static final String ORIGINAL = "r-000000000001";
  private static final String REVERSAL = "r-000000000002";
  private static final String SNAPSHOT = "8f".repeat(32);
  private static final String LATER_SNAPSHOT = "a3".repeat(32);

  @TempDir Path site;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aDifferentRunCannotOverwriteTheSelectedReportOrItsLinks(Theme theme) throws Exception {
    var view = workspace(theme);
    try {
      var shot =
          onEdt(() -> {
            var first = rollback();
            var later = apply();
            show(view, compared(first));
            show(
                view,
                WorldChangeTestHooks.state(
                    later, Phase.DEFERRED, null, later.receipts(), "Verification is pending."));
            var results = results(view);
            var report = find(results, JTextArea.class, "operationReport");
            var history = find(results, JList.class, "operationHistory");
            var receipts = find(results, JComboBox.class, "operationReceipts");
            assertEquals(2, history.getModel().getSize());
            assertTrue(report.getText().contains("Verification is pending."));
            assertEquals("r-000000000003", receipts.getSelectedItem().toString());

            history.setSelectedIndex(1);
            receipts.setSelectedIndex(1);
            var arrived =
                WorldChangeTestHooks.state(
                    later, Phase.MATCH, LATER_SNAPSHOT, List.of(), "Checked Apply.");
            results.update(arrived);
            assertTrue(report.getText().contains(SNAPSHOT));
            assertFalse(report.getText().contains(LATER_SNAPSHOT));
            assertTrue(
                report.getText().contains("Examples of differing positions: (-17, 64, 33)."));
            assertEquals("Original Apply · " + ORIGINAL, receipts.getSelectedItem().toString());
            assertEquals("Reversal · " + REVERSAL, receipts.getItemAt(0).toString());
            assertFalse(report.isEditable());
            assertSame(results.closeButton(), results.defaultButton());
            var evidence = paint(results);
            history.setSelectedIndex(0);
            assertTrue(report.getText().contains(LATER_SNAPSHOT));
            assertFalse(report.getText().contains(SNAPSHOT));
            return evidence;
          });
      var out = Files.createDirectories(Path.of("app/build/screenshots/workspace"));
      assertTrue(
          ImageIO.write(
              shot, "png", out.resolve("rollback-results-" + theme.id() + ".png").toFile()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  @Test
  void opensExactSavedArtifactsAndExplainsMissingFiles() throws Exception {
    installReceipt(ORIGINAL);
    installReceipt(REVERSAL);
    var host = onEdt(() -> GraphicsEnvironment.isHeadless() ? new JPanel() : new JFrame());
    var view = workspace(Theme.DARK);
    try {
      SwingUtilities.invokeAndWait(() -> {
        mountResultsOwner(host, view);
        show(view, compared(rollback()));
        show(
            view,
            WorldChangeTestHooks.state(
                apply(), Phase.DEFERRED, null, List.of(), "Verification is pending."));
      });
      openReceipt(view, 1, ORIGINAL);
      await(view, () -> receiptNote(view, CommandTestHooks.CHECK_ROLLED_BACK));
      openReceipt(view, 0, REVERSAL);
      await(view, () -> receiptNote(view, CommandTestHooks.CHECK_ROLLBACK));
      Files.delete(site.resolve("receipts").resolve(ORIGINAL).resolve("receipt.json"));
      openReceipt(view, 1, ORIGINAL);
      await(view, () -> receiptNote(view, "The file recording this change is missing."));
      SwingUtilities.invokeAndWait(() -> {
        var results = olderRun(view);
        find(results, JButton.class, "operationShowPlan").doClick(0);
        assertEquals(PLAN, view.selectedPlanId());
      });
      await(
          view,
          () -> {
            var reason = find(view.planPane(), JTextArea.class, "selectedPlanApplyReason");
            return PLAN.equals(view.planPane().selectedPlanId())
                && reason != null
                && reason.getText().equals("The plan file is missing.");
          });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        try {
          view.dispose();
        } finally {
          if (host instanceof JFrame frame) frame.dispose();
          else if (host.isDisplayable()) host.removeNotify();
        }
      });
    }
  }

  private static void mountResultsOwner(Container host, WorkspaceView view) {
    // A packed frame makes the owner displayable through Swing while keeping it off screen.
    if (host instanceof JFrame frame) {
      frame.setContentPane(view);
      frame.pack();
      assertSame(frame, SwingUtilities.getWindowAncestor(view));
    } else {
      // The headless fixture needs displayability for the links and cannot create a Window.
      host.setVisible(false);
      host.add(view);
      host.addNotify();
    }
    assertTrue(view.isDisplayable());
    assertFalse(view.isShowing());
  }

  private void installReceipt(String id) throws Exception {
    var fixture = Path.of("app/src/test/resources/contracts/receipt-store/rolled-back/receipts");
    var target = Files.createDirectories(site.resolve("receipts").resolve(id));
    for (String file : List.of("receipt.json", "request.json"))
      Files.copy(fixture.resolve(id).resolve(file), target.resolve(file));
  }

  private static void openReceipt(WorkspaceView view, int index, String id) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var results = olderRun(view);
      find(results, JComboBox.class, "operationReceipts").setSelectedIndex(index);
      find(results, JButton.class, "operationOpenReceipt").doClick(0);
      assertEquals(id, view.selectedReceiptId());
    });
  }

  private static OperationResults olderRun(WorkspaceView view) {
    var results = results(view);
    find(results, JList.class, "operationHistory").setSelectedIndex(1);
    return results;
  }

  private static boolean receiptNote(WorkspaceView view, String expected) {
    var note = find(view.planPane(), JTextArea.class, "receiptNote");
    return note != null && expected.equals(note.getText());
  }

  private WorkspaceView workspace(Theme theme) throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    return onEdt(() -> {
      StudioTheme.install(theme);
      var previous = WorkspaceView.hostFactory;
      StudioDesk.install();
      try {
        return new WorkspaceView(DemoSite.openLocal(site));
      } finally {
        WorkspaceView.hostFactory = previous;
      }
    });
  }

  private Operation rollback() {
    return new Operation(
        false,
        "sandbox",
        List.of(),
        List.of(REVERSAL),
        Path.of("ae"),
        site,
        PLAN,
        null,
        null,
        List.of(new Receipt(REVERSAL, ORIGINAL, Optional.of("sha256:" + SNAPSHOT))));
  }

  private Operation apply() {
    return WorldChangeTestHooks.operation(
        true,
        "sandbox",
        List.of(),
        List.of("r-000000000003"),
        Path.of("ae"),
        site,
        "p-0000000000000002",
        null,
        null);
  }

  private static State compared(Operation operation) {
    var result =
        new Compared("minecraft:overworld", 1728130, 218, 1, 38, List.of(new At(-17, 64, 33)));
    return new State(
        operation,
        Phase.ROLLED_BACK,
        SNAPSHOT,
        List.of(),
        List.of(),
        WorldChangeTestHooks.comparison(operation, result),
        Optional.of(result));
  }

  private static void show(WorkspaceView view, State state) {
    ((DeskHooks) view.dockHost()).operationChanged(state);
  }

  private static OperationResults results(WorkspaceView view) {
    var strip = find(view, OperationStrip.class, "operationProgress");
    assertNotNull(strip);
    return strip.resultsDialog();
  }

  private static void await(WorkspaceView view, BooleanSupplier condition) throws Exception {
    var changed = new CountDownLatch(1);
    Runnable observe =
        () -> {
          if (condition.getAsBoolean()) changed.countDown();
        };
    SwingUtilities.invokeAndWait(() -> {
      view.onStateChanged(observe);
      observe.run();
    });
    assertTrue(
        changed.await(5, TimeUnit.SECONDS), "The selected artifact's inspection did not appear");
  }

  private static <T> T onEdt(Callable<T> action) throws Exception {
    var task = new FutureTask<>(action);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private static BufferedImage paint(OperationResults results) {
    results.setSize(results.getPreferredSize());
    layout(results);
    var image =
        new BufferedImage(results.getWidth(), results.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = image.createGraphics();
    try {
      results.printAll(graphics);
    } finally {
      graphics.dispose();
    }
    return image;
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents())
      if (child.isVisible() && child instanceof Container nested) layout(nested);
  }
}
