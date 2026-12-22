package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.workspace.command.CommandFixture;
import org.assemblyengine.studio.workspace.command.CommandTestHooks;
import org.assemblyengine.studio.workspace.command.LocalCommandPanel;
import org.assemblyengine.studio.workspace.plan.FormatCheckPanel;
import org.assemblyengine.studio.workspace.plan.FormatRewritePanel;
import org.assemblyengine.studio.workspace.plan.PlanTestHooks;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.assemblyengine.studio.workspace.worldchange.RecoveryPanel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class CommandWindowTest {
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";

  @TempDir Path site;
  private JFrame frame;
  private WorkspaceView workspace;
  private final MutationRuns runs = new MutationRuns();

  @BeforeEach
  void open() throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    for (var receipt : java.util.List.of(FIRST, SECOND)) {
      new ApplyReceiptFixture(receipt, CommandFixture.PLAN_A, "sandbox").save(site);
    }
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      workspace =
          WorkspaceView.of(DemoSite.openLocal(site))
              .changeTheme(ignored -> {})
              .mutationRuns(runs)
              .engine(WorkspaceEngine.none())
              .build();
      frame = new JFrame("Command windows");
      frame.setContentPane(workspace);
      frame.setSize(960, 640);
      frame.setVisible(true);
    });
    WorkspaceTestSupport.awaitLoaded(workspace);
  }

  @AfterEach
  void dispose() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (workspace != null) workspace.dispose();
      if (frame != null) frame.dispose();
    });
  }

  @Test
  void checkReusesOneWindowAndKeepsTheLastRequestedReceipt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      check(FIRST);
      check(SECOND);
    });
    awaitState(() -> showing(PlanTestHooks.checkEvidencePanelClass()), "the Check receipt form");
    var dialog = onEdt(() -> onlyDialog());
    var panel = onEdt(() -> (LocalCommandPanel) dialog.getContentPane());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(SECOND, CommandTestHooks.selectedTarget(panel));
      check(FIRST);
    });
    awaitState(
        () -> FIRST.equals(CommandTestHooks.selectedTarget(panel)),
        "Check to target the earlier receipt");
    SwingUtilities.invokeAndWait(() -> {
      assertSame(dialog, onlyDialog());
      workspace.dispose();
      workspace = null;
      assertFalse(dialog.isDisplayable());
      assertFalse(runs.active());
    });
  }

  private void check(String receipt) {
    workspace.openReceipt(receipt);
    workspace.run("server.check");
  }

  @Test
  void checkRefusesAnInvalidReceiptBeforeOpeningTheWindow() throws Exception {
    var file = site.resolve("receipts").resolve(SECOND).resolve("receipt.json");
    Files.writeString(file, Files.readString(file) + "\n");
    SwingUtilities.invokeAndWait(() -> check(SECOND));
    awaitState(
        () ->
            workspace
                .statusBar()
                .message()
                .startsWith("The file recording this change is not valid."),
        "the refusal for a noncanonical receipt");
    SwingUtilities.invokeAndWait(
        () -> assertFalse(showing(PlanTestHooks.checkEvidencePanelClass())));
  }

  @Test
  void recoveryReusesOneWindowAndClosingTheSiteClosesIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> workspace.run("server.recovery"));
    awaitState(() -> showing(RecoveryPanel.class), "the Recovery form");
    var dialog = onEdt(() -> onlyDialog());
    SwingUtilities.invokeAndWait(() -> {
      workspace.run("server.recovery");
      assertSame(dialog, onlyDialog());
      workspace.dispose();
      workspace = null;
      assertFalse(dialog.isDisplayable());
    });
  }

  @Test
  void formattingReusesEachWindowAndClosingTheSiteClosesBoth() throws Exception {
    SwingUtilities.invokeAndWait(() -> workspace.run("edit.format"));
    awaitState(() -> showing(FormatRewritePanel.class), "the Format site form");
    var rewrite = onEdt(() -> onlyDialog());
    SwingUtilities.invokeAndWait(() -> {
      workspace.run("edit.format");
      assertSame(rewrite, onlyDialog());
      workspace.run("edit.check-format");
    });
    awaitState(() -> showing(FormatCheckPanel.class), "the Check formatting form");
    SwingUtilities.invokeAndWait(() -> {
      var check =
          Arrays.stream(frame.getOwnedWindows())
              .filter(window -> window != rewrite && window.isShowing())
              .findFirst()
              .orElseThrow();
      workspace.dispose();
      workspace = null;
      assertFalse(rewrite.isDisplayable());
      assertFalse(check.isDisplayable());
    });
  }

  @Test
  void changingThemeRecolorsTheRunningRecoveryDialog() throws Exception {
    SwingUtilities.invokeAndWait(() -> workspace.run("server.recovery"));
    awaitState(() -> showing(RecoveryPanel.class), "the Recovery form");
    var dialog = onEdt(() -> onlyDialog());
    for (var theme : Theme.values()) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.switchTo(theme);
        var form = WorkspaceTestSupport.component(dialog, FormLayout.Form.class);
        assertTrue(form.labelAt(2, 0).isShowing());
        assertEquals(StudioTheme.color("text-secondary"), form.labelAt(2, 0).getForeground());
      });
    }
  }

  private boolean showing(Class<?> type) {
    return Arrays.stream(frame.getOwnedWindows())
        .anyMatch(window ->
            window instanceof JDialog dialog
                && dialog.isShowing()
                && type.isInstance(dialog.getContentPane()));
  }

  private JDialog onlyDialog() {
    var dialogs =
        Arrays.stream(frame.getOwnedWindows())
            .filter(Window::isShowing)
            .filter(JDialog.class::isInstance)
            .toList();
    assertEquals(1, dialogs.size());
    return (JDialog) dialogs.getFirst();
  }
}
