package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// The status bar's engine control says which engine executable the site uses.
@Timeout(60)
class EngineControlTooltipTest {
  @Test
  void theEngineControlNamesTheChosenExecutable(@TempDir Path site) throws Exception {
    Files.writeString(site.resolve("site.ae"), "site = {}\n");
    var executable = site.resolve("ae");
    var model =
        DemoSiteFixture.localWithFakeLanguage(
            site, new UnavailableLanguageServer(), DemoSite.scanFiles(site));
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model)
              .changeTheme(theme -> {})
              .mutationRuns(new MutationRuns())
              .engine(WorkspaceEngine.fixed(new Engine(executable)))
              .build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var control = onEdt(() -> engineControl(view.statusBar()));
      awaitState(
          () -> control.getToolTipText().endsWith(": " + executable),
          "the engine executable in the control's tooltip");
      SwingUtilities.invokeAndWait(() ->
          assertEquals(
              control.getAccessibleContext().getAccessibleName() + ": " + executable,
              control.getToolTipText()));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static JButton engineControl(Component root) {
    if (root instanceof JButton button && "engineStatus".equals(button.getName())) return button;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = engineControl(child);
        if (found != null) return found;
      }
    return null;
  }
}
